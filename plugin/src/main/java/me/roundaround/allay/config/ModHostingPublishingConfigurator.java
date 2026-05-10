package me.roundaround.allay.config;

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.CurseForgeExtension;
import me.roundaround.allay.dsl.LibraryExtension;
import me.roundaround.allay.dsl.ModrinthExtension;
import me.roundaround.allay.dsl.PlatformDependencies;
import me.roundaround.allay.dsl.ReleaseExtension;
import me.roundaround.allay.dsl.VariantsExtension;
import me.roundaround.allay.publish.ReleaseMetadata;
import me.roundaround.allay.publish.UpdateCompatibilityTask;
import me.roundaround.allay.publish.UpdateDescriptionTask;
import me.roundaround.allay.publish.curseforge.PublishToCurseForgeTask;
import me.roundaround.allay.publish.modrinth.PublishToModrinthTask;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.variants.VariantJarsTask;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.file.Directory;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.Jar;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mod-hosting publishing wiring (SPEC §5.14). Owned by this configurator:
 *
 * <ul>
 *   <li>{@code publishToModrinth}, {@code publishToCurseForge} —
 *       workflow 1 (initial upload) per platform.</li>
 *   <li>{@code updateCompatibility} — workflow 2, single task with
 *       {@code --platform} CLI option.</li>
 *   <li>{@code updateDescription} — workflow 3, single task fanning out
 *       to both platforms (CF gets a write-to-disk fallback).</li>
 *   <li>{@code publishMod} — chains workflow 1 + 3 across both platforms.
 *       Workflow 2 deliberately excluded (it targets prior versions).</li>
 * </ul>
 *
 * <p>Tasks are always registered. Skip-when-projectId-unset behavior is
 * implemented inside the tasks themselves (per SPEC: silent skip when
 * the platform's projectId isn't set; loud fail when projectId is set
 * but the credential is missing).
 *
 * <p>Primary-artifact selection mirrors {@link PublishingConfigurator}:
 * the shaded JAR when bundling, otherwise the standard {@code jar}.
 * Per-variant attachments come from {@code variantJars}; the optional
 * sources JAR is gated by {@code release.sourcesJar}.
 */
public final class ModHostingPublishingConfigurator implements Configurator {

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public ModHostingPublishingConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);

        Directory releaseCacheDir = project.getLayout().getProjectDirectory()
                .dir(".gradle/allay/release");
        Provider<Directory> releaseOutputDir = project.getLayout().getBuildDirectory().dir("release");

        TaskProvider<PublishToModrinthTask> publishToModrinth =
                project.getTasks().register("publishToModrinth", PublishToModrinthTask.class, task -> {
                    task.dependsOn("assemble");
                    task.getBaseUrl().convention(
                            me.roundaround.allay.publish.modrinth.ModrinthClient.DEFAULT_BASE_URL);
                    wireSharedReleaseInputs(task, project, extension, releaseCacheDir);
                });

        TaskProvider<PublishToCurseForgeTask> publishToCurseForge =
                project.getTasks().register("publishToCurseForge", PublishToCurseForgeTask.class, task -> {
                    task.dependsOn("assemble");
                    task.getBaseUrl().convention(
                            me.roundaround.allay.publish.curseforge.CurseForgeClient.DEFAULT_BASE_URL);
                    wireSharedReleaseInputs(task, project, extension, releaseCacheDir);
                });

        TaskProvider<UpdateCompatibilityTask> updateCompatibility =
                project.getTasks().register("updateCompatibility", UpdateCompatibilityTask.class, task -> {
                    task.getModrinthBaseUrl().convention(
                            me.roundaround.allay.publish.modrinth.ModrinthClient.DEFAULT_BASE_URL);
                    task.getCurseforgeBaseUrl().convention(
                            me.roundaround.allay.publish.curseforge.CurseForgeClient.DEFAULT_BASE_URL);
                    task.getDefaultFullVersion().set(properties.fullVersion());
                    task.getCacheDirectory().set(releaseCacheDir);
                    task.getModrinthToken().set(properties.modrinthToken);
                    task.getCurseforgeToken().set(properties.curseforgeToken);
                    // Loader + Java slugs that CF needs to keep alongside MC versions
                    // when patching gameVersions (CF's gameVersions array mixes MC + loader
                    // + Java IDs). Default to the active loader's display name + the
                    // configured Java version.
                    task.getCurseforgeFixedSlugs().convention(project.provider(() ->
                            buildCurseforgeFixedSlugs()));
                });

        TaskProvider<UpdateDescriptionTask> updateDescription =
                project.getTasks().register("updateDescription", UpdateDescriptionTask.class, task -> {
                    task.getModrinthBaseUrl().convention(
                            me.roundaround.allay.publish.modrinth.ModrinthClient.DEFAULT_BASE_URL);
                    task.getOutputDirectory().set(releaseOutputDir);
                    task.getModrinthToken().set(properties.modrinthToken);
                    task.getGroupId().set(properties.groupId);
                    task.getModId().set(properties.modId);
                    // Default mod name = mod_id capitalized first-letter; consumer can override
                    // via release block (Phase 15 doesn't add a modName property; keeping the
                    // default in the task wiring is enough until a real consumer asks).
                    task.getModName().set(properties.modId);
                    task.getVersion().set(properties.modVersion);
                    task.getMinecraftVersion().set(properties.minecraftVersion);
                    task.getFullVersion().set(properties.fullVersion());
                });

        // publishMod — chains workflow 1 (both platforms in parallel where possible)
        // and workflow 3. Workflow 2 deliberately excluded (targets prior versions).
        TaskProvider<Task> publishMod =
                project.getTasks().register("publishMod", task -> {
                    task.setGroup("Allay");
                    task.setDescription("Runs workflows 1+3 for every configured platform "
                            + "(initial upload + description refresh). Depends on assemble.");
                    task.dependsOn("assemble");
                    task.dependsOn(publishToModrinth, publishToCurseForge, updateDescription);
                });

        // afterEvaluate: read DSL state to wire description file source, dependency
        // buckets, and the source/variant attachments. ModrinthExtension/CurseForgeExtension
        // / ReleaseExtension are only populated after the consumer's allay {} block runs.
        project.afterEvaluate(p -> wireDslState(
                p, extension, publishToModrinth, publishToCurseForge,
                updateCompatibility, updateDescription));
    }

    private void wireSharedReleaseInputs(
            Task taskBase, Project project, AllayExtension extension,
            Directory cacheDir) {
        // Both publish tasks share a substantial common configuration. Cast to the
        // concrete type at the call site — generics for two unrelated abstract task
        // shapes would just add ceremony.
        if (taskBase instanceof PublishToModrinthTask task) {
            task.getModName().set(properties.modId);
            task.getFullVersion().set(properties.fullVersion());
            task.getVersionType().convention(project.provider(() ->
                    ReleaseMetadata.inferVersionType(properties.modVersion.get())));
            task.getCacheDirectory().set(cacheDir);
            task.getToken().set(properties.modrinthToken);
        } else if (taskBase instanceof PublishToCurseForgeTask task) {
            task.getModName().set(properties.modId);
            task.getFullVersion().set(properties.fullVersion());
            task.getVersionType().convention(project.provider(() ->
                    ReleaseMetadata.inferVersionType(properties.modVersion.get())));
            task.getCacheDirectory().set(cacheDir);
            task.getToken().set(properties.curseforgeToken);
        }
    }

    private void wireDslState(
            Project project,
            AllayExtension extension,
            TaskProvider<PublishToModrinthTask> publishToModrinth,
            TaskProvider<PublishToCurseForgeTask> publishToCurseForge,
            TaskProvider<UpdateCompatibilityTask> updateCompatibility,
            TaskProvider<UpdateDescriptionTask> updateDescription) {

        ModrinthExtension modrinth = extension.getModrinth();
        CurseForgeExtension curseforge = extension.getCurseforge();
        ReleaseExtension release = extension.getRelease();
        VariantsExtension variants = extension.getVariants();
        LibraryExtension library = extension.getLibrary();

        boolean useShadow = !extension.isConfiguredForLibrary()
                && library.isActive(properties.libraryId.getOrNull());
        Provider<RegularFile> primaryJar = useShadow
                ? project.getTasks().named("shadowJar", ShadowJar.class)
                        .flatMap(ShadowJar::getArchiveFile)
                : project.getTasks().named("jar", Jar.class)
                        .flatMap(Jar::getArchiveFile);

        // Variant + sources attachments — derived from VariantJarsTask outputs and the
        // sourcesJar task. variantJars only emits non-BASE variants; the BASE attachment
        // IS the primary jar above.
        List<File> variantBinaries = new ArrayList<>();
        List<File> sourcesJars = new ArrayList<>();
        if (variants.hasUserVariants()) {
            collectVariantBinaries(project, variants, variantBinaries);
        }
        if (Boolean.TRUE.equals(release.getSourcesJar().getOrElse(false))) {
            File sjar = project.getTasks().named("sourcesJar", Jar.class)
                    .flatMap(Jar::getArchiveFile).get().getAsFile();
            sourcesJars.add(sjar);
        }

        // Wire the per-platform tasks.
        List<String> defaultGameVersions = release.getGameVersions().getOrElse(
                List.of(properties.minecraftVersion.get()));
        List<String> defaultLoaders = release.getLoaders().getOrElse(
                List.of(activeLoader.id()));
        String defaultVersionType = release.getVersionType().getOrElse(
                ReleaseMetadata.inferVersionType(properties.modVersion.get()));
        String changelog = readOptionalFile(release);

        publishToModrinth.configure(task -> {
            task.getProjectId().set(modrinth.getProjectId());
            task.getGameVersions().set(defaultGameVersions);
            task.getLoaders().set(defaultLoaders);
            task.getVersionType().set(defaultVersionType);
            task.getChangelog().set(changelog);
            task.getPrimaryJar().set(primaryJar);
            task.getVariantJars().setFrom(variantBinaries);
            task.getSourcesJar().setFrom(sourcesJars);
            task.getDependencies().set(toBucketMap(modrinth.getDependencies(), Object::toString));
            if (variants.hasUserVariants() || !sourcesJars.isEmpty()) {
                task.dependsOn("variantJars", "sourcesJar");
            }
        });

        publishToCurseForge.configure(task -> {
            task.getProjectId().set(curseforge.getProjectId());
            // CF's gameVersionSlugs combines MC + loader + Java in a single list.
            task.getGameVersionSlugs().set(buildCurseforgeUploadSlugs(defaultGameVersions, defaultLoaders));
            task.getVersionType().set(defaultVersionType);
            task.getChangelog().set(changelog);
            task.getPrimaryJar().set(primaryJar);
            task.getVariantJars().setFrom(variantBinaries);
            task.getSourcesJar().setFrom(sourcesJars);
            // CurseForgeDependencies stores Integer project IDs; the relations API takes
            // slugs. Stringify the IDs for now — consumers pass numeric slugs as strings
            // until a slug-aware DSL extension lands.
            task.getDependencies().set(toBucketMap(curseforge.getDependencies(), Object::toString));
            if (variants.hasUserVariants() || !sourcesJars.isEmpty()) {
                task.dependsOn("variantJars", "sourcesJar");
            }
        });

        updateCompatibility.configure(task -> {
            task.getModrinthProjectId().set(modrinth.getProjectId());
            task.getCurseforgeProjectId().set(curseforge.getProjectId());
        });

        updateDescription.configure(task -> {
            task.getModrinthProjectId().set(modrinth.getProjectId());
            task.getCurseforgeProjectId().set(curseforge.getProjectId());
            // Default description file: project root README.md, IF it exists. The
            // @Optional input lets unconfigured projects (no README, no platform IDs)
            // succeed as a no-op; the task throws inside its action when a platform
            // is configured but the file is still missing.
            if (release.getDescriptionFile().isPresent()) {
                task.getDescriptionFile().set(release.getDescriptionFile());
            } else {
                File defaultReadme = project.getLayout().getProjectDirectory()
                        .file("README.md").getAsFile();
                if (defaultReadme.isFile()) {
                    task.getDescriptionFile().set(defaultReadme);
                }
            }
        });
    }

    private static void collectVariantBinaries(
            Project project, VariantsExtension variants, List<File> outBinaries) {
        TaskProvider<Jar> jarTask = project.getTasks().named("jar", Jar.class);
        TaskProvider<VariantJarsTask> variantJarsTask =
                project.getTasks().named("variantJars", VariantJarsTask.class);

        File baseJar = jarTask.get().getArchiveFile().get().getAsFile();
        String binaryBase = baseJar.getName().endsWith(".jar")
                ? baseJar.getName().substring(0, baseJar.getName().length() - 4)
                : baseJar.getName();
        File outputDir = variantJarsTask.get().getOutputDirectory().get().getAsFile();
        for (String variant : variants.getNames()) {
            outBinaries.add(new File(outputDir, binaryBase + "-" + variant + ".jar"));
        }
    }

    /**
     * Combine MC versions + loader names + Java version into the single
     * slug list CurseForge's upload-file expects.
     */
    private List<String> buildCurseforgeUploadSlugs(
            List<String> mcVersions, List<String> loaders) {
        List<String> slugs = new ArrayList<>();
        slugs.addAll(mcVersions);
        // CurseForge's loader slugs are capitalized display names: "Fabric", "NeoForge",
        // "Forge", "Quilt". Translate the lowercase profile id to the CF form.
        for (String loaderId : loaders) {
            slugs.add(curseforgeLoaderSlug(loaderId));
        }
        // Java version: the configured java_version from properties (default 25).
        slugs.add("Java " + properties.javaVersion.get());
        return slugs;
    }

    /**
     * The same loader+Java slugs the upload uses, minus MC versions —
     * compatibility-update keeps the loader + Java entries stable while
     * shifting only the MC version set.
     */
    private List<String> buildCurseforgeFixedSlugs() {
        List<String> slugs = new ArrayList<>();
        slugs.add(curseforgeLoaderSlug(activeLoader.id()));
        slugs.add("Java " + properties.javaVersion.get());
        return slugs;
    }

    private static String curseforgeLoaderSlug(String loaderId) {
        return switch (loaderId) {
            case "fabric" -> "Fabric";
            case "neoforge" -> "NeoForge";
            case "forge" -> "Forge";
            case "quilt" -> "Quilt";
            default -> loaderId;
        };
    }

    private static <T> Map<String, List<String>> toBucketMap(
            PlatformDependencies<T> deps, java.util.function.Function<T, String> stringify) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        result.put("required", deps.getRequired().stream().map(stringify).toList());
        result.put("optional", deps.getOptional().stream().map(stringify).toList());
        result.put("incompatible", deps.getIncompatible().stream().map(stringify).toList());
        result.put("embedded", deps.getEmbedded().stream().map(stringify).toList());
        return result;
    }

    private static String readOptionalFile(ReleaseExtension release) {
        if (!release.getChangelogFile().isPresent()) return "";
        File file = release.getChangelogFile().get().getAsFile();
        if (!file.isFile()) return "";
        try {
            return java.nio.file.Files.readString(file.toPath());
        } catch (java.io.IOException e) {
            // Best-effort — empty changelog is the SPEC default.
            return "";
        }
    }
}
