package me.roundaround.allay.config;

import com.google.gson.Gson;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.game.ExtractNativesTask;
import me.roundaround.allay.game.FetchAssetIndexTask;
import me.roundaround.allay.game.FetchAssetsTask;
import me.roundaround.allay.game.FetchGameJarsTask;
import me.roundaround.allay.game.FetchVersionManifestTask;
import me.roundaround.allay.game.FetchVersionMetadataTask;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.MergeMinecraftJarsTask;
import me.roundaround.allay.game.ResolveGameLibrariesTask;
import me.roundaround.allay.game.RuleEvaluator;
import me.roundaround.allay.game.VersionMetadata;
import me.roundaround.allay.gamepatch.PatchClientJarForLaunchTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.plugins.ExtraPropertiesExtension;
import org.gradle.api.tasks.Delete;
import org.gradle.api.tasks.TaskContainer;
import org.gradle.api.tasks.TaskProvider;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Registers Allay's Mojang artifact-resolution pipeline (SPEC §5.15) and
 * wires its outputs onto the {@code minecraft} configuration so consumer
 * compileClasspath / runtimeClasspath sees the game JAR.
 *
 * <p>The cache root is computed from
 * {@code project.getGradle().getGradleUserHomeDir()} at apply time — that
 * value is part of the build's identity and stable across the
 * configuration-cache lifetime. Each task's output paths are derived
 * statically from the cache root + {@code minecraft_version}; the one
 * dynamic path (the asset index file, named after a value parsed from
 * version metadata) uses a Provider chain so the parse happens at task
 * input materialization, not at configuration time.
 *
 * <h2>Multi-subproject hoisting</h2>
 *
 * The fetch / resolve / extract tasks are registered on
 * {@link Project#getRootProject()} rather than the applying subproject.
 * Multi-loader builds apply Allay to one subproject per loader
 * ({@code :fabric}, {@code :neoforge}, {@code :forge}); each subproject's
 * cache paths point into the same per-Gradle-user-home directory, and
 * Gradle 9 flags overlapping {@code @OutputFile} declarations across
 * sibling tasks as a hard validation error at task-graph construction
 * (the validator's job is to detect undeclared inter-task dependencies,
 * which is exactly what N independent {@code :fabric:fetchVersionManifest}
 * /{@code :neoforge:fetchVersionManifest} look like to it). Hoisting to
 * a single set of root tasks eliminates the overlap by definition: the
 * first Allay-applied subproject scaffolds {@code :fetchVersionManifest}
 * et al, every sibling re-uses the same TaskProviders, and Gradle's
 * task-graph wiring through {@code flatMap}/{@code .files(provider)}
 * propagates the dependency across the project boundary cleanly.
 *
 * <p>Constraint that falls out of this: every Allay subproject in the
 * build must target the same {@code minecraft_version}. The cache layout
 * is keyed by version and a single set of root tasks can't carry two.
 * {@link #enforceVersionConsistency} fails fast on mismatch so the
 * misconfiguration surfaces with a clear message instead of silent
 * wrong-version downloads.
 */
public final class GameArtifactConfigurator implements Configurator {

    private static final String MC_VERSION_EXTRA_KEY = "allay.gameCache.minecraftVersion";

    /** Name of the Configuration that resolves the installertools fatjar. */
    private static final String INSTALLERTOOLS_CONFIGURATION = "installertools";

    /**
     * Installertools coordinate. Pinned to match NeoForm 26.1.2-1's
     * {@code preProcessJar} classpath verbatim so the merged JAR Allay
     * feeds into Vineflower is identical to what NFRT produces. Bump
     * when a NeoForm release pins a newer version.
     */
    private static final String INSTALLERTOOLS_COORDINATES =
            "net.neoforged.installertools:installertools:4.0.16:fatjar";

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public GameArtifactConfigurator(AllayProperties properties) {
        this(properties, null);
    }

    /**
     * @param activeLoader the loader this subproject targets, or
     *                     {@code null} in loader-neutral library mode where
     *                     the runtime-side launch patch doesn't apply.
     *                     Only consulted to swap the {@code runtimeOnly}
     *                     client JAR for NeoForge — Mojang's artifact-
     *                     resolution pipeline (the bulk of this
     *                     configurator) stays loader-agnostic.
     */
    public GameArtifactConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        Path cacheRoot = project.getGradle().getGradleUserHomeDir().toPath()
                .resolve("caches/allay/game");
        GameCachePaths paths = GameCachePaths.under(cacheRoot);
        String version = properties.minecraftVersion.get();

        Project root = project.getRootProject();
        enforceVersionConsistency(root, project.getPath(), version);

        // AL-015: `minecraft` carries Mojang-declared libraries ONLY now.
        // Client-JAR wiring lives in PatchGameJarConfigurator so the
        // compile-side gets the patched JAR (with consumer interface
        // injections + class tweakers applied) while the runtime side
        // keeps the raw Mojang bytecode (the loader applies its own
        // class-load-time transforms there). Both configs still extend
        // from `minecraft` to pick up libraries, preserving the SPEC §5.3
        // "consumer sees the runtime libraries" guarantee.
        Configuration minecraft = project.getConfigurations().create("minecraft", config -> {
            config.setCanBeConsumed(false);
            config.setCanBeResolved(true);
            config.setDescription(
                    "Mojang-declared runtime libraries (log4j, slf4j, brigadier, joml, lwjgl, …) — "
                            + "SPEC §5.3. The client JAR itself is wired separately per-configuration: "
                            + "patched on compileOnly, raw on runtimeOnly (AL-015).");
        });

        TaskProvider<FetchVersionManifestTask> fetchManifest = ensureRegistered(
                root, "fetchVersionManifest", FetchVersionManifestTask.class, task -> {
                    task.getOutputFile().fileValue(paths.versionManifest().toFile());
                    task.getEtagFile().fileValue(paths.versionManifestEtag().toFile());
                });

        TaskProvider<FetchVersionMetadataTask> fetchMetadata = ensureRegistered(
                root, "fetchVersionMetadata", FetchVersionMetadataTask.class, task -> {
                    task.getManifestFile().set(fetchManifest.flatMap(FetchVersionManifestTask::getOutputFile));
                    task.getMinecraftVersion().set(version);
                    task.getOutputFile().fileValue(paths.versionMetadata(version).toFile());
                });

        TaskProvider<FetchGameJarsTask> fetchGameJars = ensureRegistered(
                root, "fetchGameJars", FetchGameJarsTask.class, task -> {
                    task.getVersionMetadataFile().set(
                            fetchMetadata.flatMap(FetchVersionMetadataTask::getOutputFile));
                    task.getClientJarFile().fileValue(paths.clientJar(version).toFile());
                    task.getServerJarFile().fileValue(paths.serverJar(version).toFile());
                });

        // AL-046: register the `installertools` Configuration + the
        // `mergeMinecraftJars` task on the root project so all loader
        // subprojects share one merged JAR per MC version. The task is
        // a prerequisite for `genGameSources` (which now decompiles the
        // joined JAR rather than the raw client JAR — the joined input
        // is what lets the vineflower-plugins add-onlyin plugin emit
        // @OnlyIn annotations the loader patches expect in context).
        ensureInstallertoolsConfiguration(root);
        ensureRegistered(
                root, "mergeMinecraftJars", MergeMinecraftJarsTask.class, task -> {
                    task.getClientJar().set(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile));
                    task.getServerJar().set(fetchGameJars.flatMap(FetchGameJarsTask::getServerJarFile));
                    task.getInstallertoolsClasspath().from(
                            root.getConfigurations().getByName(INSTALLERTOOLS_CONFIGURATION));
                    task.getJoinedJar().fileValue(paths.joinedJar(version).toFile());
                });

        TaskProvider<FetchAssetIndexTask> fetchAssetIndex = ensureRegistered(
                root, "fetchAssetIndex", FetchAssetIndexTask.class, task -> {
                    task.getVersionMetadataFile().set(
                            fetchMetadata.flatMap(FetchVersionMetadataTask::getOutputFile));
                    task.getOutputDirectory().fileValue(paths.assetIndexesDir().toFile());
                });

        // The asset index file's name comes from the parsed version metadata (it isn't the
        // same as minecraft_version). We can't read the metadata at config time, so set the
        // input via a Provider chain that resolves at task input materialization.
        ensureRegistered(
                root, "fetchAssets", FetchAssetsTask.class, task -> {
                    task.dependsOn(fetchAssetIndex);
                    task.getAssetIndexFile().set(root.getLayout().file(
                            fetchMetadata.flatMap(FetchVersionMetadataTask::getOutputFile).map(rf -> {
                                try {
                                    String json = Files.readString(rf.getAsFile().toPath());
                                    VersionMetadata meta = new Gson().fromJson(json, VersionMetadata.class);
                                    return paths.assetIndex(meta.assetIndex().id()).toFile();
                                } catch (Exception e) {
                                    throw new RuntimeException(
                                            "Could not read asset index path from version metadata", e);
                                }
                            })));
                    task.getObjectsDirectory().fileValue(paths.assetObjectsDir().toFile());
                });

        TaskProvider<ResolveGameLibrariesTask> resolveLibraries = ensureRegistered(
                root, "resolveGameLibraries", ResolveGameLibrariesTask.class, task -> {
                    task.getVersionMetadataFile().set(
                            fetchMetadata.flatMap(FetchVersionMetadataTask::getOutputFile));
                    task.getLibrariesDirectory().fileValue(paths.librariesDir().toFile());
                    task.getNativeJarsListFile().fileValue(paths.nativesListFile(version).toFile());
                });

        // OS detection at config time is acceptable here — it's a build-identity input and
        // configuration cache invalidates when system properties change.
        String currentOs = RuleEvaluator.OsInfo.current().name();
        ensureRegistered(
                root, "extractNatives", ExtractNativesTask.class, task -> {
                    task.getNativeJarsListFile().set(
                            resolveLibraries.flatMap(ResolveGameLibrariesTask::getNativeJarsListFile));
                    task.getLibrariesDirectory().set(
                            resolveLibraries.flatMap(ResolveGameLibrariesTask::getLibrariesDirectory));
                    task.getNativesDirectory().fileValue(
                            paths.nativesDir(version, currentOs).toFile());
                });

        // Wire client.jar + Mojang library JARs onto the minecraft configuration so
        // consumer compileClasspath sees both the game JAR and the runtime libraries
        // Mojang's own code transitively requires (log4j, slf4j, brigadier, joml, …).
        // afterEvaluate ensures stdlib configurations (compileOnly, runtimeOnly) exist
        // before we extend them.
        //
        // The library JARs come from resolveGameLibraries — that task already downloads
        // every platform-allowed library to {gameCache}/libraries/. We expose them as a
        // FileTree dependency so Gradle realizes resolveGameLibraries automatically when
        // compileClasspath resolves. This keeps everything hermetic (no extra Maven repo
        // registration; no Gradle-side resolution); the trade-off is that IDE source
        // attachment via standard dep resolution doesn't apply (Allay's documented
        // out-of-scope per LOADER_LIBRARIES_ON_CLASSPATH.md, addressable later if needed).
        //
        // In a multi-subproject build the file collections still point at the per-loader
        // subproject's `minecraft` configuration, but the underlying TaskProviders refer
        // to the root-project tasks (see "Multi-subproject hoisting" in the class
        // javadoc). Cross-project task dependencies via flatMap/files(provider) are a
        // first-class Gradle pattern.
        project.afterEvaluate(p -> {
            p.getConfigurations().getByName("compileOnly").extendsFrom(minecraft);
            p.getConfigurations().getByName("runtimeOnly").extendsFrom(minecraft);
            p.getDependencies().add("minecraft",
                    p.files(resolveLibraries.map(t ->
                            t.getLibrariesDirectory().get().getAsFileTree()
                                    .matching(s -> s.include("**/*.jar")))));
            // AL-015: raw client JAR goes ONLY to runtimeOnly. The loader
            // applies access wideners + interface injections at class load
            // and is idempotent on the unpatched bytecode; keeping the
            // patched JAR off the runtime classpath sidesteps duplicate-
            // interface and double-widening edge cases. The compile-side
            // patched JAR is wired by PatchGameJarConfigurator (AL-015's
            // `:patchGameJarForInjection` task output).
            //
            // NeoForge carve-out: the raw Mojang launcher jar's `META-INF`
            // is missing `neoforge.mods.toml`, which is the signal
            // GameLocator.preventLoadingOfObfuscatedClientJar uses to
            // distinguish a merged dev jar from an unmodified launcher jar.
            // Without it, the raw jar is claimed and Minecraft classes
            // can't be located on the classpath — NPE in
            // VersionSupportMatrix. LaunchPatchConfigurator registers
            // `:patchClientJarForLaunch` to produce a sibling JAR with the
            // sentinel entry injected; for NeoForge we wire THAT onto
            // runtimeOnly instead of the raw jar. Other loaders keep the
            // raw jar — none of them run the same claim heuristic.
            if (activeLoader == LoaderProfile.NEOFORGE) {
                TaskProvider<PatchClientJarForLaunchTask> patchClientJarForLaunch =
                        p.getTasks().named(LaunchPatchConfigurator.PATCH_CLIENT_JAR_FOR_LAUNCH_TASK,
                                PatchClientJarForLaunchTask.class);
                p.getDependencies().add("runtimeOnly",
                        p.files(patchClientJarForLaunch.flatMap(PatchClientJarForLaunchTask::getPatchedJar)));
            } else if (activeLoader == LoaderProfile.FORGE) {
                // Forge carve-out: ForgeUserdevLaunchHandler's
                // findJarOnClasspath("client-extra") requires a JAR on
                // the classpath whose basename starts with `client-extra`
                // (FG6 normally produces this by splitting MC's
                // non-class resources into net.minecraft:client-extra:V).
                // LaunchPatchConfigurator registers
                // `:produceClientExtraForForge` to write a renamed copy
                // of the raw Mojang client.jar at
                // .gradle/allay/loader/client-extra-{mcVer}.jar. Swap
                // the raw jar for the renamed copy so the classpath
                // carries one MC-bearing JAR matching the prefix
                // rather than two differently-named copies (would
                // double-load MC classes across module boundaries).
                TaskProvider<PatchClientJarForLaunchTask> produceClientExtra =
                        p.getTasks().named(LaunchPatchConfigurator.PRODUCE_CLIENT_EXTRA_FOR_FORGE_TASK,
                                PatchClientJarForLaunchTask.class);
                p.getDependencies().add("runtimeOnly",
                        p.files(produceClientExtra.flatMap(PatchClientJarForLaunchTask::getPatchedJar)));
            } else {
                p.getDependencies().add("runtimeOnly",
                        p.files(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile)));
            }
        });

        ensureRegistered(root, "cleanGameArtifacts", Delete.class, task -> {
            task.setGroup("Allay");
            task.setDescription("Deletes Allay's per-Gradle-user-home game artifact cache.");
            task.delete(cacheRoot.toFile());
        });
    }

    /**
     * Idempotent registration of the root-project {@code installertools}
     * Configuration that {@link MergeMinecraftJarsTask} resolves its
     * fatjar from. Repository registration for the
     * {@code net.neoforged.installertools} group lives in
     * {@link SourcesConfigurator#ensureVineflowerConfiguration(Project)}
     * — that configurator's NeoForged Maven repo is keyed
     * {@code includeGroupAndSubgroups("net.neoforged")} specifically so
     * it serves both {@code net.neoforged:vineflower-plugins} and
     * {@code net.neoforged.installertools:installertools} without a
     * second repo registration.
     */
    private static void ensureInstallertoolsConfiguration(Project root) {
        if (root.getConfigurations().findByName(INSTALLERTOOLS_CONFIGURATION) != null) {
            return;
        }
        root.getConfigurations().create(INSTALLERTOOLS_CONFIGURATION, cfg -> {
            cfg.setCanBeConsumed(false);
            cfg.setCanBeResolved(true);
            // The `:fatjar` classifier already bundles every transitive
            // dep installertools needs (ASM, accesstransformers, binary-
            // patcher, etc.); flipping transitive=false sidesteps a
            // variant-ambiguity error on the unbundled
            // `binarypatcher:runtimeElements vs shadowRuntimeElements`
            // pair and avoids needing Maven Central registered just to
            // satisfy installertools' POM transitives.
            cfg.setTransitive(false);
            cfg.setDescription(
                    "Installertools fatjar classpath for `mergeMinecraftJars` (AL-046). "
                            + "Resolves at task time so the tool's deps stay off the plugin's "
                            + "own runtime classpath and the consumer's compile classpath.");
        });
        root.getDependencies().add(INSTALLERTOOLS_CONFIGURATION, INSTALLERTOOLS_COORDINATES);
    }

    /**
     * Idempotent registration: the first applying subproject creates the
     * task with the given configuration closure; subsequent siblings get
     * a {@link TaskProvider} pointing at the existing registration and
     * never re-run the closure (so {@code task.dependsOn(...)} /
     * property mutation in the closure happens exactly once, on the
     * first apply, with the first subproject's variable references).
     */
    private static <T extends Task> TaskProvider<T> ensureRegistered(
            Project project, String name, Class<T> type, Action<? super T> config) {
        TaskContainer tasks = project.getTasks();
        if (tasks.getNames().contains(name)) {
            return tasks.named(name, type);
        }
        return tasks.register(name, type, config);
    }

    /**
     * Fail fast when sibling Allay subprojects target different
     * {@code minecraft_version}s. The hoisted task set carries one
     * version's cache paths; silently using the first-registered
     * version for downstream subprojects would corrupt their builds
     * (wrong client.jar / wrong library set / wrong asset index).
     *
     * <p>Stored as an extra-property on the root project so the value
     * is visible to every sibling's {@code apply(Project)} regardless
     * of evaluation order.
     */
    private static void enforceVersionConsistency(Project root, String projectPath, String version) {
        ExtraPropertiesExtension ext = root.getExtensions().getExtraProperties();
        if (!ext.has(MC_VERSION_EXTRA_KEY)) {
            ext.set(MC_VERSION_EXTRA_KEY, version);
            return;
        }
        String registered = (String) ext.get(MC_VERSION_EXTRA_KEY);
        if (!version.equals(registered)) {
            throw new GradleException(
                    "Project '" + projectPath + "' targets minecraft_version=" + version
                            + " but a sibling Allay subproject already targeted "
                            + registered + ". Allay's per-Gradle-user-home game cache is"
                            + " keyed by Minecraft version and a single shared task set"
                            + " can't carry two — every Allay subproject in the build must"
                            + " agree on minecraft_version. Move the property to the root"
                            + " gradle.properties so it's inherited consistently.");
        }
    }
}
