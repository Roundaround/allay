package me.roundaround.allay.config;

import com.google.gson.Gson;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.game.ExtractNativesTask;
import me.roundaround.allay.game.FetchAssetIndexTask;
import me.roundaround.allay.game.FetchAssetsTask;
import me.roundaround.allay.game.ExtractPackVersionTask;
import me.roundaround.allay.game.FetchGameJarsTask;
import me.roundaround.allay.game.FetchVersionManifestTask;
import me.roundaround.allay.game.FetchVersionMetadataTask;
import me.roundaround.allay.game.GameJar;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.MergeMinecraftJarsFabricTask;
import me.roundaround.allay.game.MergeMinecraftJarsTask;
import me.roundaround.allay.game.ResolveGameLibrariesTask;
import me.roundaround.allay.game.RuleEvaluator;
import me.roundaround.allay.game.VersionMetadata;
import me.roundaround.allay.install.ParseLaunchProfileTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Action;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.Delete;
import org.gradle.api.tasks.TaskContainer;
import org.gradle.api.tasks.TaskProvider;

import java.io.File;
import java.io.IOException;
import java.util.List;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Registers Allay's Mojang artifact-resolution pipeline and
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
 * <p>All hoisted tasks use plain names ({@code fetchGameJars},
 * {@code resolveGameLibraries}, etc.) — every subproject in the build
 * shares the same {@code minecraft_version} from the root
 * {@code gradle.properties}.
 */
public final class GameArtifactConfigurator implements Configurator {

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

    /** Configuration that resolves Fabric's stitch JarMerger + its runtime deps. */
    private static final String STITCH_CONFIGURATION = "stitch";

    /**
     * Stitch coordinate — the same JarMerger Fabric Loom uses to produce its
     * {@code @Environment}-annotated merged jar. 0.6.2 is the current release.
     * Its own ASM is too old for MC 26.1's class-file version, so the
     * configuration pins ASM explicitly below.
     */
    private static final String STITCH_COORDINATES = "net.fabricmc:stitch:0.6.2";

    /**
     * ASM modules forced onto the stitch classpath. Stitch 0.6.2 bundles an
     * ASM that predates the JDK 25 class-file version MC 26.1 compiles to;
     * 9.9 reads it. {@code asm-util} is required by stitch's {@code Main}
     * static init ({@code TraceClassVisitor}).
     */
    private static final List<String> STITCH_ASM_COORDINATES = List.of(
            "org.ow2.asm:asm:9.9",
            "org.ow2.asm:asm-tree:9.9",
            "org.ow2.asm:asm-commons:9.9",
            "org.ow2.asm:asm-util:9.9",
            "org.ow2.asm:asm-analysis:9.9");

    static final String FABRIC_REPOSITORY_NAME = "AllayFabricMaven";
    private static final String FABRIC_REPOSITORY_URL = "https://maven.fabricmc.net/";
    private static final String STITCH_DEPS_REPOSITORY_NAME = "AllayStitchDepsMaven";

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

        // `minecraft` carries Mojang-declared libraries ONLY. Client-JAR wiring
        // lives in PatchGameJarConfigurator so the compile-side gets the patched
        // JAR (with consumer interface injections + class tweakers applied) while
        // the runtime side keeps the raw Mojang bytecode (the loader applies its
        // own class-load-time transforms there). Both configs still extend from
        // `minecraft` to pick up libraries so the consumer sees the runtime libraries.
        Configuration minecraft = project.getConfigurations().create("minecraft", config -> {
            config.setCanBeConsumed(false);
            config.setCanBeResolved(true);
            config.setDescription(
                    "Mojang-declared runtime libraries (log4j, slf4j, brigadier, joml, lwjgl, …). "
                            + "The client JAR itself is wired separately per-configuration: "
                            + "patched on compileOnly, raw on runtimeOnly.");
        });

        boolean offline = root.getGradle().getStartParameter().isOffline();
        TaskProvider<FetchVersionManifestTask> fetchManifest = ensureRegistered(
                root, "fetchVersionManifest", FetchVersionManifestTask.class, task -> {
                    task.getOutputFile().fileValue(paths.versionManifest().toFile());
                    task.getEtagFile().fileValue(paths.versionManifestEtag().toFile());
                    task.getOffline().set(offline);
                    // Always run the (cheap, ETag-revalidating) action so a newly
                    // released MC version is picked up instead of being masked by a
                    // stale UP-TO-DATE cache. Degrades to the cache when offline.
                    task.getOutputs().upToDateWhen(t -> false);
                });

        TaskProvider<FetchVersionMetadataTask> fetchMetadata = ensureRegistered(
                root, "fetchVersionMetadata",
                FetchVersionMetadataTask.class, task -> {
                    task.getManifestFile().set(fetchManifest.flatMap(FetchVersionManifestTask::getOutputFile));
                    task.getMinecraftVersion().set(version);
                    task.getOutputFile().fileValue(paths.versionMetadata(version).toFile());
                });

        TaskProvider<FetchGameJarsTask> fetchGameJars = ensureRegistered(
                root, "fetchGameJars",
                FetchGameJarsTask.class, task -> {
                    task.getVersionMetadataFile().set(
                            fetchMetadata.flatMap(FetchVersionMetadataTask::getOutputFile));
                    task.getClientJarFile().fileValue(paths.clientJar(version).toFile());
                    task.getServerJarFile().fileValue(paths.serverJar(version).toFile());
                });

        // pack_version sidecar: four integers read out of the client JAR so
        // populateModResources can declare the resource pack format as a task
        // input without fingerprinting a 250 MB jar. Root-project scoped like
        // its siblings — one extraction per (machine, MC version).
        ensureRegistered(
                root, "extractPackVersion",
                ExtractPackVersionTask.class, task -> {
                    task.getClientJarFile().set(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile));
                    task.getOutputFile().fileValue(paths.packVersion(version).toFile());
                });

        //: register the `installertools` Configuration + the
        // `mergeMinecraftJars` task on the root project so all loader
        // subprojects share one merged JAR per MC version. The task is
        // a prerequisite for `genGameSources` (which now decompiles the
        // joined JAR rather than the raw client JAR — the joined input
        // is what lets the vineflower-plugins add-onlyin plugin emit
        // @OnlyIn annotations the loader patches expect in context).
        ensureInstallertoolsConfiguration(root);
        TaskProvider<MergeMinecraftJarsTask> mergeJars = ensureRegistered(
                root, "mergeMinecraftJars",
                MergeMinecraftJarsTask.class, task -> {
                    task.getClientJar().set(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile));
                    task.getServerJar().set(fetchGameJars.flatMap(FetchGameJarsTask::getServerJarFile));
                    task.getInstallertoolsClasspath().from(
                            root.getConfigurations().getByName(INSTALLERTOOLS_CONFIGURATION));
                    task.getJoinedJar().fileValue(paths.joinedJar(version).toFile());
                });

        // Fabric's own merge (stitch JarMerger → @Environment),
        // registered alongside the installertools merge so a Fabric subproject
        // compiles and decompiles against a jar independent of NeoForge's
        // @OnlyIn. Registered unconditionally (lazy); only realized when a
        // Fabric subproject's patch / decompile task consumes its output.
        ensureStitchConfiguration(root);
        TaskProvider<MergeMinecraftJarsFabricTask> mergeJarsFabric = ensureRegistered(
                root, "mergeMinecraftJarsFabric",
                MergeMinecraftJarsFabricTask.class, task -> {
                    task.getClientJar().set(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile));
                    task.getServerBundlerJar().set(fetchGameJars.flatMap(FetchGameJarsTask::getServerJarFile));
                    task.getStitchClasspath().from(
                            root.getConfigurations().getByName(STITCH_CONFIGURATION));
                    task.getMinecraftVersion().set(version);
                    task.getJoinedJar().fileValue(paths.joinedFabricJar(version).toFile());
                });

        TaskProvider<FetchAssetIndexTask> fetchAssetIndex = ensureRegistered(
                root, "fetchAssetIndex",
                FetchAssetIndexTask.class, task -> {
                    task.getVersionMetadataFile().set(
                            fetchMetadata.flatMap(FetchVersionMetadataTask::getOutputFile));
                    task.getOutputDirectory().fileValue(paths.assetIndexesDir().toFile());
                });

        // The asset index file's name comes from the parsed version metadata (it isn't the
        // same as minecraft_version). We can't read the metadata at config time, so set the
        // input via a Provider chain that resolves at task input materialization.
        ensureRegistered(
                root, "fetchAssets",
                FetchAssetsTask.class, task -> {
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
                root, "resolveGameLibraries",
                ResolveGameLibrariesTask.class, task -> {
                    task.getVersionMetadataFile().set(
                            fetchMetadata.flatMap(FetchVersionMetadataTask::getOutputFile));
                    task.getLibrariesDirectory().fileValue(paths.librariesDir(version).toFile());
                    task.getNativeJarsListFile().fileValue(paths.nativesListFile(version).toFile());
                });

        // OS detection at config time is acceptable here — it's a build-identity input and
        // configuration cache invalidates when system properties change.
        String currentOs = RuleEvaluator.OsInfo.current().name();
        ensureRegistered(
                root, "extractNatives",
                ExtractNativesTask.class, task -> {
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
            // The production install's launch profile provides the
            // runtime classpath: loader-patched MC, loader libs, Mojang
            // libs. Added to runtimeOnly only — compile-time MC classes
            // come from GameSourceAttachConfigurator's patched-client
            // Maven dep (which carries source attachment for IDE nav),
            // and compile-time libs come from the `minecraft` config above.
            boolean usesInstall = (activeLoader == LoaderProfile.NEOFORGE
                    || activeLoader == LoaderProfile.FORGE
                    || activeLoader == LoaderProfile.FABRIC);
            if (usesInstall) {
                TaskProvider<ParseLaunchProfileTask> parseLaunchProfile =
                        p.getTasks().named(
                                LoaderInstallConfigurator.PARSE_LAUNCH_PROFILE_TASK,
                                ParseLaunchProfileTask.class);
                Provider<List<File>> launchClasspath = parseLaunchProfile
                        .flatMap(ParseLaunchProfileTask::getClasspathFile)
                        .map(rf -> {
                            try {
                                return Files.readAllLines(rf.getAsFile().toPath()).stream()
                                        .map(File::new)
                                        .toList();
                            } catch (IOException e) {
                                throw new RuntimeException(
                                        "Could not read launch-classpath manifest from "
                                                + rf.getAsFile(), e);
                            }
                        });
                // The install's Minecraft jars (the vanilla jar every launch profile
                // ends with, plus Forge's binpatched client jar) carry Mojang line
                // numbers and have no sources, so IntelliJ would wrap them as a
                // second Minecraft library that mixin-target navigation resolves
                // into. Show the IDE the line-mapped joined jar instead once it
                // exists; runClient still launches the real install
                // (RunConfigConfigurator).
                String loaderVersion = properties.resolvedLoaderVersion().get();
                Path installDir = LoaderInstallConfigurator.installCacheRoot(
                        root.getGradle().getGradleUserHomeDir().toPath(), activeLoader.id(), loaderVersion, version);
                java.util.Set<File> minecraftJars = new java.util.HashSet<>();
                minecraftJars.add(installDir.resolve("versions").resolve(version).resolve(version + ".jar").toFile());
                if (LoaderInstallConfigurator.installProducesPatchedMinecraftJar(activeLoader)) {
                    minecraftJars.add(installDir.resolve(LoaderInstallConfigurator.patchedMinecraftJarRelativePath(
                            activeLoader, loaderVersion, version)).toFile());
                }
                File linemappedJar = paths.joinedLinemappedJar(
                        version, activeLoader.decompileProfile().id()).toFile();
                launchClasspath = launchClasspath.map(files ->
                        GameJar.withLinemappedMinecraft(files, minecraftJars, linemappedJar));
                p.getDependencies().add("runtimeOnly", p.files(launchClasspath));
            }
            // Fabric: add the stitch-merged JAR on runtimeOnly as a fallback for
            // test runs (Fabric's launch profile doesn't include MC). Same jar the
            // compile patch, the decompile and runClient use — and the one
            // linkGameSourcesFabric puts a -sources.jar beside for the IDE.
            if (activeLoader == LoaderProfile.FABRIC) {
                String fabricProfile = LoaderProfile.FABRIC.decompileProfile().id();
                p.getDependencies().add("runtimeOnly", p.files(GameJar.preferLinemapped(
                        p.getProviders(),
                        paths.joinedFabricJar(version).toFile(),
                        paths.joinedLinemappedJar(version, fabricProfile).toFile())).builtBy(mergeJarsFabric));
            }
        });

        ensureRegistered(root, "cleanGameArtifacts", Delete.class, task -> {
            task.setGroup(AllayTaskGroups.CLEANUP);
            task.setDescription("Deletes Allay's per-Gradle-user-home game artifact cache.");
            task.delete(cacheRoot.toFile());
        });
    }

    /**
     * NeoForged Maven repository name. Shared with {@link SourcesConfigurator}
     * which also needs it for the NeoForm Vineflower plugin pack. Registered
     * here (idempotent) because {@code GameArtifactConfigurator} runs before
     * {@code SourcesConfigurator} and the installertools dep needs it first.
     */
    static final String NEOFORGED_REPOSITORY_NAME = "AllayNeoForgedMaven";
    private static final String NEOFORGED_REPOSITORY_URL = "https://maven.neoforged.net/releases/";

    static void ensureNeoForgedRepo(Project root) {
        if (root.getRepositories().findByName(NEOFORGED_REPOSITORY_NAME) != null) {
            return;
        }
        root.getRepositories().maven(r -> {
            r.setName(NEOFORGED_REPOSITORY_NAME);
            r.setUrl(NEOFORGED_REPOSITORY_URL);
            r.content(c -> c.includeGroupAndSubgroups("net.neoforged"));
        });
    }

    /**
     * Idempotent registration of the root-project {@code installertools}
     * Configuration that {@link MergeMinecraftJarsTask} resolves its
     * fatjar from.
     */
    private static void ensureInstallertoolsConfiguration(Project root) {
        ensureNeoForgedRepo(root);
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
                    "Installertools fatjar classpath for `mergeMinecraftJars`. "
                            + "Resolves at task time so the tool's deps stay off the plugin's "
                            + "own runtime classpath and the consumer's compile classpath.");
        });
        root.getDependencies().add(INSTALLERTOOLS_CONFIGURATION, INSTALLERTOOLS_COORDINATES);
    }

    /**
     * Idempotent registration of the root-project {@code stitch} Configuration
     * that {@link MergeMinecraftJarsFabricTask} resolves Fabric's JarMerger
     * from. Stitch lives on Fabric's Maven; ASM + guava come from
     * Central. Transitive resolution is off so stitch's own (too-old) ASM
     * can't win over the pinned 9.9 the MC 26.1 class-file version needs.
     */
    private static void ensureStitchConfiguration(Project root) {
        ensureFabricRepo(root);
        if (root.getRepositories().findByName(STITCH_DEPS_REPOSITORY_NAME) == null) {
            root.getRepositories().mavenCentral(r -> {
                r.setName(STITCH_DEPS_REPOSITORY_NAME);
                // includeGroupAndSubgroups, not includeGroup: ASM's parent POM is
                // `org.ow2:ow2`, so a group-exact `org.ow2.asm` filter can't read
                // the parent and resolution fails. The subgroup form covers both.
                r.content(c -> c.includeGroupAndSubgroups("org.ow2"));
            });
        }
        if (root.getConfigurations().findByName(STITCH_CONFIGURATION) != null) {
            return;
        }
        root.getConfigurations().create(STITCH_CONFIGURATION, cfg -> {
            cfg.setCanBeConsumed(false);
            cfg.setCanBeResolved(true);
            cfg.setTransitive(false);
            cfg.setDescription(
                    "Fabric stitch JarMerger classpath for `mergeMinecraftJarsFabric` "
                            + "(stitch + pinned ASM 9.9). Resolves at task time so the tool's "
                            + "deps stay off the plugin and consumer classpaths.");
        });
        root.getDependencies().add(STITCH_CONFIGURATION, STITCH_COORDINATES);
        for (String asm : STITCH_ASM_COORDINATES) {
            root.getDependencies().add(STITCH_CONFIGURATION, asm);
        }
    }

    static void ensureFabricRepo(Project root) {
        if (root.getRepositories().findByName(FABRIC_REPOSITORY_NAME) != null) {
            return;
        }
        root.getRepositories().maven(r -> {
            r.setName(FABRIC_REPOSITORY_NAME);
            r.setUrl(FABRIC_REPOSITORY_URL);
            r.content(c -> c.includeGroup("net.fabricmc"));
        });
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

}
