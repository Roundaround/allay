package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import me.roundaround.allay.annotations.ProcessAnnotationsTask;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.LibraryExtension;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.resources.PopulateModResourcesTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.file.DuplicatesStrategy;
import org.gradle.api.file.FileCollection;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.language.jvm.tasks.ProcessResources;

/**
 * Registers {@link PopulateModResourcesTask} and folds its output into
 * the standard {@code processResources} task with INCLUDE duplicate
 * strategy (SPEC §5.5). Disabled in library mode (SPEC §4.5) — the
 * library publishes its own hand-written resources.
 *
 * <p>The active loader's {@code modManifestPath()} drives where the
 * patched manifest lands (e.g. {@code fabric.mod.json} for Fabric,
 * {@code META-INF/neoforge.mods.toml} for NeoForge).
 */
public final class ResourcesConfigurator implements Configurator {

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public ResourcesConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        TaskProvider<ProcessAnnotationsTask> processAnnotations =
                project.getTasks().named("processAnnotations", ProcessAnnotationsTask.class);

        // AL-001 follow-on: AllayExtension exists by the time this configurator
        // runs (ExtensionsConfigurator is invoked first in AllayPlugin.apply,
        // before the configurator chain). Capture once so the register block
        // below can pull description / authors / repository providers directly
        // off the extension; convention inheritance in ExtensionsConfigurator
        // means the values flow up from the umbrella's `allay { … }` block
        // through each loader subproject's extension automatically.
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);

        TaskProvider<PopulateModResourcesTask> populate = project.getTasks().register(
                "populateModResources", PopulateModResourcesTask.class, task -> {
                    task.dependsOn(processAnnotations);
                    task.getScanResultFile().set(
                            processAnnotations.flatMap(ProcessAnnotationsTask::getOutputFile));

                    SourceSet main = project.getExtensions()
                            .getByType(JavaPluginExtension.class)
                            .getSourceSets()
                            .getByName(SourceSet.MAIN_SOURCE_SET_NAME);
                    // Project resources dirs split across two task inputs:
                    //   - getProjectResourcesDir(): the primary
                    //     src/main/resources/ — used for the source mod
                    //     manifest + as the canonical home for hand-authored
                    //     mixin configs.
                    //   - getAdditionalResourcesDirs(): every other resource
                    //     root the consumer registered via
                    //     `sourceSets.main.resources.srcDir(...)` (typical in
                    //     source-merged multi-loader builds where common/'s
                    //     lang files live alongside fabric/'s).
                    // Lang merging walks both sets so source-merged keys reach
                    // the merged output; manifest + mixin handling stays on
                    // the primary dir since those have a single canonical home.
                    var existingResourceDirs = main.getResources().getSrcDirs().stream()
                            .filter(java.io.File::isDirectory)
                            .toList();
                    if (!existingResourceDirs.isEmpty()) {
                        task.getProjectResourcesDir().set(existingResourceDirs.get(0));
                        if (existingResourceDirs.size() > 1) {
                            task.getAdditionalResourcesDirs().setFrom(
                                    existingResourceDirs.subList(1, existingResourceDirs.size()));
                        }
                    }

                    task.getGroupId().set(properties.groupId);
                    task.getModId().set(properties.modId);
                    task.getModVersion().set(properties.modVersion);
                    task.getFullVersion().set(properties.fullVersion());
                    task.getMinecraftVersion().set(properties.minecraftVersion);
                    // AL-010 sentinel resolution — wired via the resolved
                    // Provider so a =latest value in gradle.properties is
                    // expanded against the curated table at task-input
                    // materialization (task execution) time.
                    task.getLoaderVersion().set(properties.resolvedLoaderVersion());
                    task.getAllayVersion().set(AllayVersion.read());
                    task.getFabricApiVersion().set(properties.resolvedFabricVersion());
                    task.getLoaderId().set(activeLoader.id());
                    task.getModManifestPath().set(activeLoader.modManifestPath());
                    // AL-001 follow-on: hoisted identity-level properties.
                    // Wired as Provider chains so the umbrella → loader-subproject
                    // convention path stays lazy; .set(Provider) on each side
                    // keeps the value resolution at task-execution time.
                    task.getModDescription().set(extension.getDescription());
                    task.getModAuthors().set(extension.getAuthors());
                    task.getModRepository().set(extension.getRepository());
                    // SPEC §5.17: Class Tweaker is the universal source
                    // format. Source is always `{modId}.classtweaker`;
                    // output is the active loader's native path (same
                    // file for Fabric/Quilt, AT path for NeoForge/Forge).
                    // The populate task dispatches between copy-through
                    // and translate based on whether the two paths match.
                    task.getClassTweakerSourcePath().set(
                            properties.modId.map(modId -> modId + ".classtweaker"));
                    task.getNativeOutputPath().set(
                            properties.modId.map(activeLoader::accessTransformsPath));

                    task.getOutputDirectory().set(
                            project.getLayout().getBuildDirectory().dir("allay/resources"));
                });

        // Fold the output into processResources so the merged lang + generated mixin
        // configs + patched manifest end up inside the consumer's JAR alongside their
        // hand-written resources. INCLUDE strategy means our generated files override
        // any source file at the same path (the patched manifest replaces the source one).
        project.getTasks().named("processResources", ProcessResources.class, task -> {
            task.dependsOn(populate);
            task.from(populate.flatMap(PopulateModResourcesTask::getOutputDirectory));
            task.setDuplicatesStrategy(DuplicatesStrategy.INCLUDE);

            // SPEC §5.17.4: on NeoForge / Forge the consumer's
            // `{modId}.classtweaker` is a build-time input only — the
            // loader reads `META-INF/accesstransformer.cfg` (which the
            // populate task generates) and would ignore the .classtweaker
            // file. Exclude it from processResources so we don't ship a
            // dead resource. On Fabric / Quilt the same file IS the
            // runtime artifact, so it stays.
            if (activeLoader == LoaderProfile.NEOFORGE || activeLoader == LoaderProfile.FORGE) {
                task.exclude(properties.modId.get() + ".classtweaker");
            }
        });

        // Library mode: disable the task. The library project ships hand-authored
        // resources and doesn't want them clobbered by the patcher.
        // Outside library mode: wire the {libId}Bundle configuration (registered
        // by LibraryBundleConfigurator in afterEvaluate too) onto
        // populateModResources so library lang files merge alongside project ones.
        // The captured `extension` above is the same AllayExtension instance —
        // afterEvaluate fires on the same project, and there's exactly one
        // AllayExtension per project. Reusing the outer reference avoids a
        // shadow declaration; the inner block still runs in afterEvaluate so
        // configureForLibrary() / library bundle wiring see the user's final
        // DSL state.
        project.afterEvaluate(p -> {
            if (extension.isConfiguredForLibrary()) {
                populate.configure(t -> t.setEnabled(false));
                return;
            }
            wireLibraryBundleJars(p, extension, populate, properties);
        });
    }

    /**
     * If the consumer opted into a library, find the {@code {libId}Bundle}
     * configuration registered by {@link LibraryBundleConfigurator} and feed
     * it onto the populate task as {@code libraryBundleJars}. Both
     * configurators run in {@code afterEvaluate}; relying on configuration
     * iteration order is fine because Gradle invokes {@code afterEvaluate}
     * actions in registration order, and {@link LibraryBundleConfigurator}
     * is registered later in the configurator chain — by the time this
     * action runs, the bundle config exists.
     */
    private static void wireLibraryBundleJars(
            Project project,
            AllayExtension extension,
            TaskProvider<PopulateModResourcesTask> populate,
            AllayProperties properties) {
        LibraryExtension library = extension.getLibrary();
        String libraryId = properties.libraryId.getOrNull();
        if (libraryId == null || libraryId.isBlank() || !library.isActive(libraryId)) {
            return;
        }
        LibraryIdentity identity = LibraryIdentity.parse(libraryId);
        Configuration bundle = project.getConfigurations().findByName(identity.bundleConfigurationName());
        if (bundle == null) {
            // LibraryBundleConfigurator skipped registration — should not happen
            // when library.isActive() is true and we're not in library mode, but
            // a defensive log keeps a future regression visible without crashing.
            project.getLogger().warn(
                    "Allay: library is active but bundle configuration '{}' is missing — "
                            + "library lang merge will skip.",
                    identity.bundleConfigurationName());
            return;
        }
        FileCollection bundleFiles = bundle;
        // Compute the post-Shadow relocated package prefix for the library:
        // {groupId}.{modId}.{libId}. The Phase 11e Shadow JAR step will
        // perform that exact relocation; PopulateModResourcesTask uses the
        // value here to rewrite each library mixin config's `package` field
        // so it points at the post-relocation classes (SPEC §5.4 step 5).
        populate.configure(task -> {
            task.getLibraryBundleJars().from(bundleFiles);
            task.getLibraryAssetNamespace().set(identity.assetNamespace());
            task.getLibraryPackagePrefix().set(identity.packagePrefix());
            task.getRelocatedLibraryPackagePrefix().set(
                    properties.groupId.zip(properties.modId, (group, mod) ->
                            group + "." + mod + "." + identity.id()));
            task.dependsOn(bundleFiles);
        });
    }
}
