package me.roundaround.allay.config;

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.CurseForgeExtension;
import me.roundaround.allay.dsl.ModrinthExtension;
import me.roundaround.allay.dsl.PlatformDependencies;
import me.roundaround.allay.dsl.ReleaseExtension;
import me.roundaround.allay.game.FetchVersionManifestTask;
import me.roundaround.allay.publish.AbstractUpdateCompatibilityTask;
import me.roundaround.allay.publish.AbstractUpdateDescriptionTask;
import me.roundaround.allay.publish.ReleaseMetadata;
import me.roundaround.allay.publish.RenderDescriptionsTask;
import me.roundaround.allay.publish.UpdateCompatibilityTask;
import me.roundaround.allay.publish.UpdateCurseForgeCompatibilityTask;
import me.roundaround.allay.publish.UpdateCurseForgeDescriptionTask;
import me.roundaround.allay.publish.UpdateModrinthCompatibilityTask;
import me.roundaround.allay.publish.UpdateModrinthDescriptionTask;
import me.roundaround.allay.publish.curseforge.CurseForgeEnvironments;
import me.roundaround.allay.publish.curseforge.PublishToCurseForgeTask;
import me.roundaround.allay.publish.description.DescriptionTokens;
import me.roundaround.allay.publish.modrinth.PublishToModrinthTask;
import me.roundaround.allay.runs.LoaderProfile;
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
import java.util.List;
import java.util.Map;

/**
 * Mod-hosting publishing wiring. Owned by this configurator:
 *
 * <ul>
 *   <li>{@code publishToModrinth}, {@code publishToCurseForge} —
 *       workflow 1 (initial upload) per platform.</li>
 *   <li>{@code updateModrinthCompatibility}, {@code updateCurseForgeCompatibility},
 *       {@code updateCompatibility} — workflow 2, per platform plus an umbrella
 *       worker narrowable with {@code --platform}.</li>
 *   <li>{@code renderDescriptions} — workflow 3 offline: source to one
 *       paste-ready file per platform, no credentials.</li>
 *   <li>{@code updateModrinthDescription}, {@code updateCurseForgeDescription},
 *       {@code updateDescription} — workflow 3, per platform plus a
 *       {@code dependsOn} aggregator umbrella (CF gets a write-to-disk fallback).</li>
 *   <li>{@code publishMod} — chains workflow 1 + 3 across both platforms.
 *       Workflow 2 deliberately excluded (it targets prior versions).</li>
 * </ul>
 *
 * <p>Tasks are always registered. Skip-when-projectId-unset behavior is
 * implemented inside the tasks themselves (silent skip when
 * the platform's projectId isn't set; loud fail when projectId is set
 * but the credential is missing).
 *
 * <p>Primary-artifact selection mirrors {@link PublishingConfigurator}:
 * the shaded JAR when bundling, otherwise the standard {@code jar}. The
 * optional sources JAR is gated by {@code release.sourcesJar}.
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

        // Workflow 2 — per-host workers + an umbrella worker (the umbrella can't be a
        // dependsOn aggregator: Gradle won't forward --add-version through dependencies).
        TaskProvider<UpdateModrinthCompatibilityTask> updateModrinthCompatibility =
                project.getTasks().register("updateModrinthCompatibility",
                        UpdateModrinthCompatibilityTask.class,
                        task -> wireCompatibilityInputs(task, releaseCacheDir));
        TaskProvider<UpdateCurseForgeCompatibilityTask> updateCurseForgeCompatibility =
                project.getTasks().register("updateCurseForgeCompatibility",
                        UpdateCurseForgeCompatibilityTask.class,
                        task -> wireCompatibilityInputs(task, releaseCacheDir));
        TaskProvider<UpdateCompatibilityTask> updateCompatibility =
                project.getTasks().register("updateCompatibility", UpdateCompatibilityTask.class,
                        task -> wireCompatibilityInputs(task, releaseCacheDir));

        // Workflow 3 — per-host workers + a dependsOn aggregator umbrella (description
        // has no per-invocation mutation options to forward, so the umbrella can fan out).
        TaskProvider<UpdateModrinthDescriptionTask> updateModrinthDescription =
                project.getTasks().register("updateModrinthDescription",
                        UpdateModrinthDescriptionTask.class, task -> {
                            task.getModrinthBaseUrl().convention(
                                    me.roundaround.allay.publish.modrinth.ModrinthClient.DEFAULT_BASE_URL);
                            task.getModrinthToken().set(properties.modrinthToken);
                            task.getOutputDirectory().set(releaseOutputDir);
                            wireDescriptionBindings(task, extension);
                        });
        TaskProvider<UpdateCurseForgeDescriptionTask> updateCurseForgeDescription =
                project.getTasks().register("updateCurseForgeDescription",
                        UpdateCurseForgeDescriptionTask.class, task -> {
                            task.getOutputDirectory().set(releaseOutputDir);
                            wireDescriptionBindings(task, extension);
                        });
        TaskProvider<RenderDescriptionsTask> renderDescriptions =
                project.getTasks().register("renderDescriptions",
                        RenderDescriptionsTask.class, task -> {
                            task.getOutputDirectory().set(releaseOutputDir);
                            wireDescriptionBindings(task, extension);
                        });
        TaskProvider<Task> updateDescription =
                project.getTasks().register("updateDescription", task -> {
                    task.setGroup(AllayTaskGroups.PUBLISHING);
                    task.setDescription("Refreshes every configured platform's project body from the description "
                            + "source (workflow 3). Modrinth uploads via API; CurseForge writes the rendered "
                            + "markdown to disk for manual paste.");
                    task.dependsOn(updateModrinthDescription, updateCurseForgeDescription);
                });

        // publishMod — chains workflow 1 (both platforms in parallel where possible)
        // and workflow 3. Workflow 2 deliberately excluded (targets prior versions).
        TaskProvider<Task> publishMod =
                project.getTasks().register("publishMod", task -> {
                    task.setGroup(AllayTaskGroups.PUBLISHING);
                    task.setDescription("Runs workflows 1+3 for every configured platform "
                            + "(initial upload + description refresh). Depends on assemble.");
                    task.dependsOn("assemble");
                    task.dependsOn(publishToModrinth, publishToCurseForge, updateDescription);
                });

        // afterEvaluate: read DSL state to wire description file source, dependency
        // buckets, and the optional sources attachment. ModrinthExtension/CurseForgeExtension
        // / ReleaseExtension are only populated after the consumer's allay {} block runs.
        project.afterEvaluate(p -> wireDslState(
                p, extension, publishToModrinth, publishToCurseForge,
                List.of(updateModrinthCompatibility, updateCurseForgeCompatibility, updateCompatibility),
                updateModrinthDescription, updateCurseForgeDescription, renderDescriptions));
    }

    private void wireSharedReleaseInputs(
            Task taskBase, Project project, AllayExtension extension,
            Directory cacheDir) {
        // Both publish tasks share a substantial common configuration. Cast to the
        // concrete type at the call site — generics for two unrelated abstract task
        // shapes would just add ceremony.
        if (taskBase instanceof PublishToModrinthTask task) {
            wireSharedNaming(task.getModName(), task.getModVersion(), task.getMinecraftVersion(),
                    task.getLoaderId(), task.getLoaderDisplayName(), extension);
            task.getVersionType().convention(project.provider(() ->
                    ReleaseMetadata.inferVersionType(properties.modVersion.get())));
            task.getCacheDirectory().set(cacheDir);
            task.getToken().set(properties.modrinthToken);
        } else if (taskBase instanceof PublishToCurseForgeTask task) {
            wireSharedNaming(task.getModName(), task.getModVersion(), task.getMinecraftVersion(),
                    task.getLoaderId(), task.getLoaderDisplayName(), extension);
            task.getVersionType().convention(project.provider(() ->
                    ReleaseMetadata.inferVersionType(properties.modVersion.get())));
            task.getCacheDirectory().set(cacheDir);
            task.getToken().set(properties.curseforgeToken);
        }
    }

    /** Shared naming inputs: friendly name (displayName, else mod_id) + the slug/title tokens. */
    private void wireSharedNaming(
            org.gradle.api.provider.Property<String> modName,
            org.gradle.api.provider.Property<String> modVersion,
            org.gradle.api.provider.Property<String> minecraftVersion,
            org.gradle.api.provider.Property<String> loaderId,
            org.gradle.api.provider.Property<String> loaderDisplayName,
            AllayExtension extension) {
        modName.set(extension.getDisplayName().orElse(properties.modId));
        modVersion.set(properties.modVersion);
        minecraftVersion.set(properties.minecraftVersion);
        loaderId.set(activeLoader.id());
        loaderDisplayName.set(activeLoader.pascalCaseName());
    }

    /** Shared compatibility-task inputs (both per-host workers + the umbrella). projectIds are wired in afterEvaluate. */
    private void wireCompatibilityInputs(
            AbstractUpdateCompatibilityTask task, Directory cacheDir) {
        task.getModrinthBaseUrl().convention(
                me.roundaround.allay.publish.modrinth.ModrinthClient.DEFAULT_BASE_URL);
        task.getCurseforgeBaseUrl().convention(
                me.roundaround.allay.publish.curseforge.CurseForgeClient.DEFAULT_BASE_URL);
        // Default published version = the same loader-distinct slug workflow 1 writes
        // ({modVersion}+{minecraftVersion}-{loaderId}), so a no-args run resolves the cache entry.
        task.getDefaultFullVersion().set(versionSlug());
        task.getCacheDirectory().set(cacheDir);
        task.getModrinthToken().set(properties.modrinthToken);
        task.getCurseforgeToken().set(properties.curseforgeToken);
    }

    /** Shared description-task token bindings (both per-host workers). projectIds + file are wired in afterEvaluate. */
    private void wireDescriptionBindings(DescriptionTokens task, AllayExtension extension) {
        task.getGroupId().set(properties.groupId);
        task.getModId().set(properties.modId);
        // ${MOD_NAME} expands to the friendly displayName (else mod_id) — same as the publish titles.
        task.getModName().set(extension.getDisplayName().orElse(properties.modId));
        task.getVersion().set(properties.modVersion);
        task.getMinecraftVersion().set(properties.minecraftVersion);
        task.getFullVersion().set(properties.fullVersion());
    }

    /** The loader-distinct version slug: {@code {modVersion}+{minecraftVersion}-{loaderId}}. */
    private Provider<String> versionSlug() {
        return properties.modVersion.zip(properties.minecraftVersion,
                (mv, mc) -> mv + "+" + mc + "-" + activeLoader.id());
    }

    private void wireDslState(
            Project project,
            AllayExtension extension,
            TaskProvider<PublishToModrinthTask> publishToModrinth,
            TaskProvider<PublishToCurseForgeTask> publishToCurseForge,
            List<TaskProvider<? extends AbstractUpdateCompatibilityTask>> compatibilityTasks,
            TaskProvider<UpdateModrinthDescriptionTask> updateModrinthDescription,
            TaskProvider<UpdateCurseForgeDescriptionTask> updateCurseForgeDescription,
            TaskProvider<RenderDescriptionsTask> renderDescriptions) {

        ModrinthExtension modrinth = extension.getModrinth();
        CurseForgeExtension curseforge = extension.getCurseforge();
        ReleaseExtension release = extension.getRelease();

        boolean useShadow = !extension.isLibraryMode()
                && LibraryBundleConfigurator.hasLibraryDeps(project);
        Provider<RegularFile> primaryJar = useShadow
                ? project.getTasks().named("shadowJar", ShadowJar.class)
                        .flatMap(ShadowJar::getArchiveFile)
                : project.getTasks().named("jar", Jar.class)
                        .flatMap(Jar::getArchiveFile);

        // Optional sources attachment on the Modrinth/CF upload — gated by
        // release.sourcesJar (default false). The Maven publication always
        // includes a sources JAR regardless; this controls only the upload.
        List<File> sourcesJars = new ArrayList<>();
        if (Boolean.TRUE.equals(release.getSourcesJar().getOrElse(false))) {
            File sjar = project.getTasks().named("sourcesJar", Jar.class)
                    .flatMap(Jar::getArchiveFile).get().getAsFile();
            sourcesJars.add(sjar);
        }

        // Wire the per-platform tasks.
        String defaultVersionType = release.getVersionType().getOrElse(
                ReleaseMetadata.inferVersionType(properties.modVersion.get()));

        // Changelog: resolve WHICH file at config time (deterministic from
        // mod_version + minecraft_version); the tasks read its CONTENTS at
        // execution so same-version edits always take effect. A
        // {version}+{mc} file wins over a bare {version} file, so an MC bump
        // can carry its own notes. Inline entries override the file.
        File explicitChangelog = release.getChangelogFile().isPresent()
                ? release.getChangelogFile().get().getAsFile() : null;
        File changelogDir = release.getChangelogDir().isPresent()
                ? release.getChangelogDir().get().getAsFile() : null;
        File resolvedChangelogFile = me.roundaround.allay.publish.ChangelogRenderer.resolveFile(
                explicitChangelog, changelogDir, properties.modVersion.get(), properties.minecraftVersion.get());
        List<String> changelogEntries = release.getChangelog().getOrElse(List.of());

        // Platform loader-compatibility list (default the active loader). NOT the
        // name/slug — a Fabric build can mark itself fabric + quilt here.
        List<String> declaredLoaders = release.getLoaders().getOrElse(List.of());
        List<String> compatLoaders = declaredLoaders.isEmpty()
                ? List.of(activeLoader.id()) : declaredLoaders;
        List<String> curseforgeLoaderSlugs = compatLoaders.stream()
                .map(ModHostingPublishingConfigurator::curseforgeLoaderSlug).toList();

        // CF refuses an upload with no Environment-group entry; default both sides.
        List<String> curseforgeEnvironmentSlugs = curseforgeEnvironmentSlugs(release);

        // Mojang manifest (root-hoisted task) enumerates the in-range point
        // releases for minecraftVersions("a".."b"). Optional — when the task
        // isn't present the title range falls back to the two endpoints.
        Provider<RegularFile> manifestFile = null;
        TaskProvider<FetchVersionManifestTask> fetchManifest = null;
        if (project.getRootProject().getTasks().getNames().contains("fetchVersionManifest")) {
            fetchManifest = project.getRootProject().getTasks()
                    .named("fetchVersionManifest", FetchVersionManifestTask.class);
            manifestFile = fetchManifest.flatMap(FetchVersionManifestTask::getOutputFile);
        }
        final Provider<RegularFile> manifest = manifestFile;
        final TaskProvider<FetchVersionManifestTask> manifestTask = fetchManifest;

        publishToModrinth.configure(task -> {
            task.getProjectId().set(modrinth.getProjectId());
            task.getGameVersionsExplicit().set(release.getGameVersions());
            task.getRangeStart().set(release.getMinecraftVersionRangeStart());
            task.getRangeEnd().set(release.getMinecraftVersionRangeEnd());
            task.getLoaders().set(compatLoaders);
            if (manifest != null) {
                task.getVersionManifest().set(manifest);
                task.dependsOn(manifestTask);
            }
            task.getVersionType().set(defaultVersionType);
            task.getChangelogEntries().set(changelogEntries);
            if (resolvedChangelogFile != null) {
                task.getChangelogFile().set(resolvedChangelogFile);
            }
            task.getPrimaryJar().set(primaryJar);
            task.getSourcesJar().setFrom(sourcesJars);
            task.getDependencies().set(toBucketMap(modrinth.getDependencies(), Object::toString));
            if (!sourcesJars.isEmpty()) {
                task.dependsOn("sourcesJar");
            }
        });

        publishToCurseForge.configure(task -> {
            task.getProjectId().set(curseforge.getProjectId());
            task.getGameVersionsExplicit().set(release.getGameVersions());
            task.getRangeStart().set(release.getMinecraftVersionRangeStart());
            task.getRangeEnd().set(release.getMinecraftVersionRangeEnd());
            task.getLoaderSlugs().set(curseforgeLoaderSlugs);
            task.getEnvironmentSlugs().set(curseforgeEnvironmentSlugs);
            if (manifest != null) {
                task.getVersionManifest().set(manifest);
                task.dependsOn(manifestTask);
            }
            task.getVersionType().set(defaultVersionType);
            task.getChangelogEntries().set(changelogEntries);
            if (resolvedChangelogFile != null) {
                task.getChangelogFile().set(resolvedChangelogFile);
            }
            task.getPrimaryJar().set(primaryJar);
            task.getSourcesJar().setFrom(sourcesJars);
            // CurseForgeDependencies stores Integer project IDs; the relations API takes
            // slugs. Stringify the IDs for now — consumers pass numeric slugs as strings
            // until a slug-aware DSL extension lands.
            task.getDependencies().set(toBucketMap(curseforge.getDependencies(), Object::toString));
            if (!sourcesJars.isEmpty()) {
                task.dependsOn("sourcesJar");
            }
        });

        // Non-MC slugs CF keeps alongside the MC versions when patching gameVersions —
        // its array mixes all three groups, and dropping the environment entries fails
        // the update the same way it fails an upload.
        List<String> curseforgeFixedSlugs = new ArrayList<>(curseforgeLoaderSlugs);
        curseforgeFixedSlugs.addAll(curseforgeEnvironmentSlugs);

        // Both per-host workers and the umbrella read both projectIds; the out-of-scope
        // one is simply never queried, so setting both everywhere is harmless.
        for (TaskProvider<? extends AbstractUpdateCompatibilityTask> compat : compatibilityTasks) {
            compat.configure(task -> {
                task.getModrinthProjectId().set(modrinth.getProjectId());
                task.getCurseforgeProjectId().set(curseforge.getProjectId());
                task.getCurseforgeFixedSlugs().set(curseforgeFixedSlugs);
            });
        }

        // Default description file: project root README.md, IF it exists. The @Optional
        // input lets unconfigured projects (no README, no platform IDs) succeed as a
        // no-op; each task throws inside its action only when its platform is configured
        // but the file is still missing.
        File descriptionFile = resolveDescriptionFile(project, release);
        updateModrinthDescription.configure(task -> {
            task.getModrinthProjectId().set(modrinth.getProjectId());
            if (descriptionFile != null) {
                task.getDescriptionFile().set(descriptionFile);
            }
        });
        updateCurseForgeDescription.configure(task -> {
            task.getCurseforgeProjectId().set(curseforge.getProjectId());
            if (descriptionFile != null) {
                task.getDescriptionFile().set(descriptionFile);
            }
        });
        renderDescriptions.configure(task -> {
            if (descriptionFile != null) {
                task.getDescriptionFile().set(descriptionFile);
            }
        });

        configurePublishOrder(project, publishToModrinth, publishToCurseForge);
    }

    /**
     * The description source: explicit {@code release.descriptionFile}, else the first
     * of {@code DESCRIPTION.md} / {@code README.md} that exists, each tried in this
     * project then the root project, else null.
     *
     * <p>DESCRIPTION.md wins so a repo can keep its README aimed at contributors
     * (badges, build instructions) while the mod pages get prose written for players.
     * README.md stays in the chain so consumers that never split keep working.
     */
    private static File resolveDescriptionFile(Project project, ReleaseExtension release) {
        if (release.getDescriptionFile().isPresent()) {
            return release.getDescriptionFile().get().getAsFile();
        }
        // In a multi-loader build this configurator applies to each loader subproject,
        // which has no description file of its own — fall back to the repo root where
        // the shared one lives. (Single-project consumers: rootProject == project.)
        for (String name : List.of("DESCRIPTION.md", "README.md")) {
            File local = project.getLayout().getProjectDirectory().file(name).getAsFile();
            if (local.isFile()) {
                return local;
            }
            File root = project.getRootProject().getLayout().getProjectDirectory()
                    .file(name).getAsFile();
            if (root.isFile()) {
                return root;
            }
        }
        return null;
    }

    /**
     * Under an umbrella, order this loader's upload tasks after the previous
     * loader's in {@code allay.publishLoaderOrder} (default
     * {@code [forge, neoforge, fabric]}) via {@code mustRunAfter}, so a single
     * root invocation (e.g. {@code ./gradlew publishMod}) uploads loaders in a
     * controlled sequence and the last one shows up as newest. Single-project
     * consumers and loaders absent from the order/build are no-ops.
     */
    private void configurePublishOrder(
            Project project,
            TaskProvider<PublishToModrinthTask> publishToModrinth,
            TaskProvider<PublishToCurseForgeTask> publishToCurseForge) {
        Project root = project.getRootProject();
        if (root == project) {
            return;  // single-project consumer — one loader, nothing to order
        }
        AllayExtension rootExtension = root.getExtensions().findByType(AllayExtension.class);
        List<String> order = rootExtension != null
                ? rootExtension.getPublishLoaderOrder().getOrElse(List.of())
                : List.of("forge", "neoforge", "fabric");
        String previousLoaderId = previousLoaderId(activeLoader.id(), order);
        if (previousLoaderId == null) {
            return;  // first in the order, or this loader isn't listed
        }
        Project previous = findLoaderSubproject(root, previousLoaderId);
        if (previous == null) {
            return;  // the preceding loader isn't part of this build
        }
        String prev = previous.getPath().equals(":") ? "" : previous.getPath();
        publishToModrinth.configure(task -> task.mustRunAfter(prev + ":publishToModrinth"));
        publishToCurseForge.configure(task -> task.mustRunAfter(prev + ":publishToCurseForge"));
    }

    /** The loader id that should upload immediately before {@code loaderId} per {@code order}, or {@code null}. */
    static String previousLoaderId(String loaderId, List<String> order) {
        int index = order.indexOf(loaderId);
        return index > 0 ? order.get(index - 1) : null;
    }

    /** The subproject whose resolved {@code loader} id matches, or {@code null}. */
    private static Project findLoaderSubproject(Project root, String loaderId) {
        for (Project subproject : root.getSubprojects()) {
            Object loader = subproject.findProperty("loader");
            if (loaderId.equals(loader != null ? loader.toString() : "fabric")) {
                return subproject;
            }
        }
        return null;
    }

    /** {@code release.environments} in CF slug casing, defaulting to both sides. */
    private static List<String> curseforgeEnvironmentSlugs(ReleaseExtension release) {
        List<String> declared = release.getEnvironments().getOrElse(List.of());
        return declared.isEmpty()
                ? CurseForgeEnvironments.BOTH
                : declared.stream().map(CurseForgeEnvironments::slug).toList();
    }

    private static String curseforgeLoaderSlug(String loaderId) {
        return switch (loaderId) {
            case "fabric" -> "Fabric";
            case "quilt" -> "Quilt";
            case "neoforge" -> "NeoForge";
            case "forge" -> "Forge";
            // Any other loader the consumer lists: capitalize first letter (CF's
            // modloader slugs are capitalized). Unrecognized slugs are warned +
            // dropped by the task, so a miss is non-fatal.
            default -> loaderId.isEmpty() ? loaderId
                    : Character.toUpperCase(loaderId.charAt(0)) + loaderId.substring(1);
        };
    }

    private static <T> Map<String, List<String>> toBucketMap(
            PlatformDependencies<T> deps, java.util.function.Function<T, String> stringify) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        result.put("required", deps.getRequired().get().stream().map(stringify).toList());
        result.put("optional", deps.getOptional().get().stream().map(stringify).toList());
        result.put("incompatible", deps.getIncompatible().get().stream().map(stringify).toList());
        result.put("embedded", deps.getEmbedded().get().stream().map(stringify).toList());
        return result;
    }
}
