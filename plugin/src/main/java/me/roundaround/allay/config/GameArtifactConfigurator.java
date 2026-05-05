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
import me.roundaround.allay.game.ResolveGameLibrariesTask;
import me.roundaround.allay.game.RuleEvaluator;
import me.roundaround.allay.game.VersionMetadata;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.tasks.Delete;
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
 */
public final class GameArtifactConfigurator implements Configurator {

    private final AllayProperties properties;

    public GameArtifactConfigurator(AllayProperties properties) {
        this.properties = properties;
    }

    @Override
    public void apply(Project project) {
        Path cacheRoot = project.getGradle().getGradleUserHomeDir().toPath()
                .resolve("caches/allay/game");
        GameCachePaths paths = GameCachePaths.under(cacheRoot);
        String version = properties.minecraftVersion.get();

        Configuration minecraft = project.getConfigurations().create("minecraft", config -> {
            config.setCanBeConsumed(false);
            config.setCanBeResolved(true);
            config.setDescription("The Minecraft game JAR plus Mojang-declared libraries (SPEC §5.3).");
        });

        TaskProvider<FetchVersionManifestTask> fetchManifest = project.getTasks().register(
                "fetchVersionManifest", FetchVersionManifestTask.class, task -> {
                    task.getOutputFile().fileValue(paths.versionManifest().toFile());
                    task.getEtagFile().fileValue(paths.versionManifestEtag().toFile());
                });

        TaskProvider<FetchVersionMetadataTask> fetchMetadata = project.getTasks().register(
                "fetchVersionMetadata", FetchVersionMetadataTask.class, task -> {
                    task.getManifestFile().set(fetchManifest.flatMap(FetchVersionManifestTask::getOutputFile));
                    task.getMinecraftVersion().set(properties.minecraftVersion);
                    task.getOutputFile().fileValue(paths.versionMetadata(version).toFile());
                });

        TaskProvider<FetchGameJarsTask> fetchGameJars = project.getTasks().register(
                "fetchGameJars", FetchGameJarsTask.class, task -> {
                    task.getVersionMetadataFile().set(
                            fetchMetadata.flatMap(FetchVersionMetadataTask::getOutputFile));
                    task.getClientJarFile().fileValue(paths.clientJar(version).toFile());
                    task.getServerJarFile().fileValue(paths.serverJar(version).toFile());
                });

        TaskProvider<FetchAssetIndexTask> fetchAssetIndex = project.getTasks().register(
                "fetchAssetIndex", FetchAssetIndexTask.class, task -> {
                    task.getVersionMetadataFile().set(
                            fetchMetadata.flatMap(FetchVersionMetadataTask::getOutputFile));
                    task.getOutputDirectory().fileValue(paths.assetIndexesDir().toFile());
                });

        // The asset index file's name comes from the parsed version metadata (it isn't the
        // same as minecraft_version). We can't read the metadata at config time, so set the
        // input via a Provider chain that resolves at task input materialization.
        TaskProvider<FetchAssetsTask> fetchAssets = project.getTasks().register(
                "fetchAssets", FetchAssetsTask.class, task -> {
                    task.dependsOn(fetchAssetIndex);
                    task.getAssetIndexFile().set(project.getLayout().file(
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

        TaskProvider<ResolveGameLibrariesTask> resolveLibraries = project.getTasks().register(
                "resolveGameLibraries", ResolveGameLibrariesTask.class, task -> {
                    task.getVersionMetadataFile().set(
                            fetchMetadata.flatMap(FetchVersionMetadataTask::getOutputFile));
                    task.getLibrariesDirectory().fileValue(paths.librariesDir().toFile());
                    task.getNativeJarsListFile().fileValue(paths.nativesListFile(version).toFile());
                });

        // OS detection at config time is acceptable here — it's a build-identity input and
        // configuration cache invalidates when system properties change.
        String currentOs = RuleEvaluator.OsInfo.current().name();
        TaskProvider<ExtractNativesTask> extractNatives = project.getTasks().register(
                "extractNatives", ExtractNativesTask.class, task -> {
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
        project.afterEvaluate(p -> {
            p.getConfigurations().getByName("compileOnly").extendsFrom(minecraft);
            p.getConfigurations().getByName("runtimeOnly").extendsFrom(minecraft);
            p.getDependencies().add("minecraft",
                    p.files(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile)));
            p.getDependencies().add("minecraft",
                    p.files(resolveLibraries.map(t ->
                            t.getLibrariesDirectory().get().getAsFileTree()
                                    .matching(s -> s.include("**/*.jar")))));
        });

        project.getTasks().register("cleanGameArtifacts", Delete.class, task -> {
            task.setGroup("Allay");
            task.setDescription("Deletes Allay's per-Gradle-user-home game artifact cache.");
            task.delete(cacheRoot.toFile());
        });

        // Suppress static-analysis warnings about unused TaskProviders.
        project.getLogger().debug("Registered Phase 5 tasks: {} {} {} {} {} {} {}",
                fetchManifest.getName(), fetchMetadata.getName(), fetchGameJars.getName(),
                fetchAssetIndex.getName(), fetchAssets.getName(), resolveLibraries.getName(),
                extractNatives.getName());
    }
}
