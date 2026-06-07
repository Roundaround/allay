package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.game.FetchGameJarsTask;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.MergeMinecraftJarsFabricTask;
import me.roundaround.allay.game.MergeMinecraftJarsTask;
import me.roundaround.allay.game.ResolveGameLibrariesTask;
import me.roundaround.allay.sources.GenGameSourcesTask;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.runs.LoaderProfile.DecompileProfile;
import me.roundaround.allay.sources.GenPatchedGameSourcesTask;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskContainer;
import org.gradle.api.tasks.TaskProvider;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.nio.file.Path;

/**
 * Wires AL-011 ({@code genGameSources{Profile}}) and AL-012
 * ({@code genPatchedGameSources}).
 *
 * <h2>AL-011: per-profile global cache</h2>
 *
 * The decompile step is isolated per {@link DecompileProfile} because
 * the NeoForm-compatible Vineflower configuration (plugin pack with
 * unfinal-params + {@code @OnlyIn}) produces output that differs from
 * a clean vanilla decompile. NeoForge and Forge share the
 * {@link DecompileProfile#NEOFORM NEOFORM} profile (their loader-patch
 * pipelines need the plugin pack's output as a baseline); Fabric uses
 * {@link DecompileProfile#VANILLA VANILLA} (plain Vineflower, no
 * plugins, no NeoForge-specific annotations).
 *
 * <p>Each profile's decompile task is hoisted onto the root project and
 * cached at {@code {gradleUserHome}/caches/allay/game/sources/{mcVersion}/{profileId}/client.jar}.
 * A multi-loader build runs at most two decompiles (one per profile);
 * NeoForge + Forge collapse to one.
 *
 * <h2>AL-012: project-local patched cache</h2>
 *
 * {@code genPatchedGameSources} is registered per-applying-project
 * (no hoist) because the patches are derived from THIS project's
 * source tree. Each project's task reads from its loader's decompile
 * profile output.
 */
public final class SourcesConfigurator implements Configurator {

    private static final String VINEFLOWER_COORDINATES = "org.vineflower:vineflower:1.11.2";

    /**
     * NeoForged's Vineflower SPI plugin pack. Contains unfinal-params
     * (load-bearing for the loader-patch pipeline) and add-onlyin
     * ({@code @OnlyIn} annotations needed by 72 NeoForge userdev
     * patches). Only added to the NEOFORM Vineflower configuration.
     */
    private static final String VINEFLOWER_PLUGINS_COORDINATES =
            "net.neoforged:vineflower-plugins:0.1.5";

    private static final String VINEFLOWER_REPOSITORY_NAME = "AllayVineflower";

    private final AllayProperties properties;
    private final @Nullable LoaderProfile activeLoader;

    public SourcesConfigurator(AllayProperties properties) {
        this(properties, null);
    }

    public SourcesConfigurator(AllayProperties properties,
                               @Nullable LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        Project root = project.getRootProject();
        Path gameCacheRoot = root.getGradle().getGradleUserHomeDir().toPath().resolve("caches/allay/game");
        GameCachePaths paths = GameCachePaths.under(gameCacheRoot);
        String version = properties.minecraftVersion.get();

        DecompileProfile profile = activeLoader != null
                ? activeLoader.decompileProfile()
                : DecompileProfile.VANILLA;

        ensureVineflowerConfiguration(root, profile);
        TaskProvider<GenGameSourcesTask> genGameSources =
                ensureGenGameSourcesRegistered(root, paths, version, profile);

        registerPatchedSourcesTask(project, genGameSources, version, profile);
    }

    /**
     * Idempotent registration of the profile-specific Vineflower
     * configuration on the root project. NEOFORM gets the plugin pack;
     * VANILLA gets plain Vineflower.
     */
    private static void ensureVineflowerConfiguration(Project root, DecompileProfile profile) {
        String configName = "vineflower" + profile.pascalCase();
        if (root.getConfigurations().findByName(configName) != null) {
            return;
        }
        root.getConfigurations().create(configName, cfg -> {
            cfg.setCanBeConsumed(false);
            cfg.setCanBeResolved(true);
            cfg.setDescription(
                    "Vineflower decompiler classpath for genGameSources"
                            + profile.pascalCase() + " (AL-011 " + profile.id() + " profile).");
        });
        root.getDependencies().add(configName, VINEFLOWER_COORDINATES);
        if (profile == DecompileProfile.NEOFORM) {
            root.getDependencies().add(configName, VINEFLOWER_PLUGINS_COORDINATES);
            GameArtifactConfigurator.ensureNeoForgedRepo(root);
        }

        if (root.getRepositories().findByName(VINEFLOWER_REPOSITORY_NAME) == null) {
            root.getRepositories().mavenCentral(r -> {
                r.setName(VINEFLOWER_REPOSITORY_NAME);
                r.content(c -> c.includeGroup("org.vineflower"));
            });
        }
    }

    /**
     * Idempotent registration of the profile-specific
     * {@code genGameSources{Profile}} task on the root project.
     */
    private static TaskProvider<GenGameSourcesTask> ensureGenGameSourcesRegistered(
            Project root, GameCachePaths paths, String version, DecompileProfile profile) {
        TaskContainer tasks = root.getTasks();
        String taskName = "genGameSources" + profile.pascalCase();
        if (tasks.getNames().contains(taskName)) {
            return tasks.named(taskName, GenGameSourcesTask.class);
        }
        TaskProvider<ResolveGameLibrariesTask> resolveLibraries =
                tasks.named("resolveGameLibraries", ResolveGameLibrariesTask.class);
        String configName = "vineflower" + profile.pascalCase();
        Configuration vineflower = root.getConfigurations().getByName(configName);

        return tasks.register(taskName, GenGameSourcesTask.class, task -> {
            // NEOFORM decompiles the merged client+server JAR whose
            // bytecode carries the @OnlyIn annotations the loader-patch
            // pipeline's context lines expect. VANILLA decompiles the
            // raw client JAR — no merge step, no @OnlyIn injection.
            if (profile == DecompileProfile.NEOFORM) {
                TaskProvider<MergeMinecraftJarsTask> mergeJars =
                        tasks.named("mergeMinecraftJars", MergeMinecraftJarsTask.class);
                task.getClientJar().set(mergeJars.flatMap(MergeMinecraftJarsTask::getJoinedJar));
            } else if (profile == DecompileProfile.FABRIC) {
                // AL-055: decompile Fabric's own stitch-merged jar (@Environment),
                // so the IDE sources match the compile jar and match Fabric Loom.
                TaskProvider<MergeMinecraftJarsFabricTask> mergeJarsFabric =
                        tasks.named("mergeMinecraftJarsFabric", MergeMinecraftJarsFabricTask.class);
                task.getClientJar().set(mergeJarsFabric.flatMap(MergeMinecraftJarsFabricTask::getJoinedJar));
            } else {
                TaskProvider<FetchGameJarsTask> fetchJars =
                        tasks.named("fetchGameJars", FetchGameJarsTask.class);
                task.getClientJar().set(fetchJars.flatMap(FetchGameJarsTask::getClientJarFile));
            }
            task.getLibraryJars().from(resolveLibraries.map(t ->
                    t.getLibrariesDirectory().get().getAsFileTree()
                            .matching(s -> s.include("**/*.jar"))));
            task.getVineflowerClasspath().from(vineflower);
            task.getSourcesJar().fileValue(paths.gameSourcesJar(version, profile.id()).toFile());
        });
    }

    /**
     * Per-applying-project registration of {@code genPatchedGameSources}.
     * Reads from the profile-specific decompile output.
     */
    private void registerPatchedSourcesTask(
            Project project, TaskProvider<GenGameSourcesTask> genGameSources,
            String version, DecompileProfile profile) {
        File patchedDir = new File(project.getProjectDir(), ".gradle/allay/game/versions/" + version);
        File patchedJar = new File(patchedDir, "client-sources.jar");

        JavaPluginExtension javaExt = project.getExtensions().getByType(JavaPluginExtension.class);
        SourceSet main = javaExt.getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME);

        // Only NEOFORM output has @OnlyIn; only NeoForge uses NEOFORM
        // and it wants the annotations. Currently always false — kept
        // as a guard in case a future loader shares NEOFORM without
        // having distmarker on its classpath.
        boolean needsDistMarkerStrip =
                profile == DecompileProfile.NEOFORM && activeLoader != LoaderProfile.NEOFORGE;

        TaskProvider<GenPatchedGameSourcesTask> patchedTask = project.getTasks().register(
                "genPatchedGameSources", GenPatchedGameSourcesTask.class, task -> {
                    task.setGroup(AllayTaskGroups.SETUP);
                    task.setDescription("Generate patched MC sources JAR with consumer interface injections + class tweaker directives applied.");
                    task.getRawSourcesJar().set(genGameSources.flatMap(GenGameSourcesTask::getSourcesJar));
                    task.getSourceRoots().from(project.provider(main.getJava()::getSrcDirs));
                    task.getPatchedSourcesJar().fileValue(patchedJar);
                    task.getReportDir().set(new File(patchedDir, "report"));
                    task.getStripDistMarkerAnnotations().set(needsDistMarkerStrip);
                });

        project.afterEvaluate(p -> {
            String modId = properties.modId.getOrNull();
            if (modId == null) return;
            for (File resourcesDir : main.getResources().getSrcDirs()) {
                File candidate = new File(resourcesDir, modId + ".classtweaker");
                if (candidate.isFile()) {
                    patchedTask.configure(t -> t.getClassTweakerSource().set(candidate));
                    return;
                }
            }
        });
    }
}
