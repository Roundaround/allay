package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.LibraryExtension;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.library.GenerateBundleInfoTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.ConfigurationContainer;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;

import java.util.List;

/**
 * Registers the library bundle configurations (SPEC §5.4 step 1).
 *
 * <p>For an opted-in library (non-blank {@code version} + non-empty
 * {@code modules} on {@link LibraryExtension}), this configurator creates:
 *
 * <ul>
 *   <li>{@code {libId}Bundle} — the binary-JAR feed Shadow consumes.
 *       Non-transitive (the library's own module graph closure was already
 *       computed by {@link LibraryExtension#expandedModuleIds()}; pulling
 *       transitives would drag in the library's own dependencies, which
 *       are owned by the consumer's normal {@code implementation}
 *       configuration).</li>
 *   <li>{@code {libId}BundleSources} — the {@code :sources}-classifier
 *       sibling, kept on a separate configuration so the IDE can attach
 *       sources without ever leaking the source files into a source set
 *       (SPEC §5.4: "library is never extracted into the consumer's
 *       source set").</li>
 * </ul>
 *
 * <p>Both configurations are non-visible — they're internal plumbing the
 * Shadow JAR pipeline reads from, not something the consumer should depend
 * on directly. Per-module dependencies are added via
 * {@link LibraryExtension#resolvedArtifactIds(String)}, which folds in the
 * {@code perLoader} flag and the transitive module-dep expansion.
 */
public final class LibraryBundleConfigurator implements Configurator {

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public LibraryBundleConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);

        // Register generateBundleInfo at apply time so build scripts and other
        // configurators can reference it via tasks.named at config time. The
        // task is disabled in afterEvaluate when the library isn't active.
        // (Same lesson as Phase 10's VariantsConfigurator: registering inside
        // afterEvaluate means tasks.named<...>("generateBundleInfo") fails
        // for build scripts that try to look it up.)
        TaskProvider<GenerateBundleInfoTask> generateBundleInfo = project.getTasks().register(
                "generateBundleInfo", GenerateBundleInfoTask.class, task -> {
                    task.getGroupId().set(properties.groupId);
                    task.getModId().set(properties.modId);
                    task.getModVersion().set(properties.modVersion);
                    task.getMinecraftVersion().set(properties.minecraftVersion);
                    task.getFullVersion().set(properties.fullVersion());
                    // BundleInfoFqn comes from the library identity — read lazily
                    // via project.provider so the value materializes after the
                    // consumer's library.coordinates assignment in afterEvaluate.
                    task.getBundleInfoFqn().set(project.provider(() ->
                            extension.getLibrary().getIdentity().bundleInfoClass()));
                    task.getOutputDirectory().set(
                            project.getLayout().getBuildDirectory().dir("generated/sources/java/bundle-info"));
                });

        // Library DSL is populated from the consumer's allay { library { ... } }
        // block, which only runs after plugin-apply. Defer the
        // configuration-creation + source-set wiring to afterEvaluate.
        project.afterEvaluate(p -> {
            LibraryExtension library = extension.getLibrary();

            if (!library.isActive() || extension.isConfiguredForLibrary()) {
                // No bundling needed — either the consumer didn't opt in, or
                // this project IS the library (it doesn't bundle itself).
                generateBundleInfo.configure(t -> t.setEnabled(false));
                return;
            }

            registerBundleConfigurations(p, library);
            wireBundleInfoIntoSourceSet(p, generateBundleInfo);
        });
    }

    private void registerBundleConfigurations(Project project, LibraryExtension library) {
        LibraryIdentity identity = library.getIdentity();
        ConfigurationContainer configurations = project.getConfigurations();
        DependencyHandler dependencies = project.getDependencies();

        String bundleName = identity.bundleConfigurationName();
        String sourcesName = bundleName + "Sources";

        // Single-config bucket form: accepts dependency declarations AND
        // can be resolved into files (the Shadow JAR pulls files off this
        // configuration). The role-based dependencyScope+resolvable pair
        // would be cleaner long-term but the consumer DSL ergonomics —
        // adding deps to a single named config — match this form.
        // setVisible is deprecated in Gradle 9; visibility is irrelevant
        // here since this configuration isn't published.
        Configuration bundle = configurations.create(bundleName, c -> {
            c.setTransitive(false);
            c.setCanBeConsumed(false);
            c.setCanBeResolved(true);
            c.setDescription(
                    "Binary JARs of the bundled library (" + identity.group()
                            + ":" + identity.id() + ") that the Shadow JAR consumes.");
        });

        Configuration sources = configurations.create(sourcesName, c -> {
            c.setTransitive(false);
            c.setCanBeConsumed(false);
            c.setCanBeResolved(true);
            c.setDescription(
                    "Source JARs of the bundled library (" + identity.group()
                            + ":" + identity.id() + ") for IDE attach. "
                            + "NEVER added to a source set.");
        });

        String fullVersion = library.fullVersion(properties.minecraftVersion.get());
        List<String> artifactIds = library.resolvedArtifactIds(activeLoader.id());

        for (String artifactId : artifactIds) {
            String coord = identity.group() + ":" + artifactId + ":" + fullVersion;
            dependencies.add(bundle.getName(), coord);
            // Sources sibling — same coord with :sources classifier appended
            // via the single-string colon form. The Map<String,String> form
            // is deprecated in Gradle 9.
            dependencies.add(sources.getName(), coord + ":sources");
        }
    }

    private static void wireBundleInfoIntoSourceSet(
            Project project, TaskProvider<GenerateBundleInfoTask> generateBundleInfo) {
        JavaPluginExtension java = project.getExtensions().getByType(JavaPluginExtension.class);
        SourceSet main = java.getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME);
        main.getJava().srcDir(generateBundleInfo);
    }
}
