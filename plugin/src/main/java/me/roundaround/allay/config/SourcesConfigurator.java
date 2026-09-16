package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.MergeMinecraftJarsFabricTask;
import me.roundaround.allay.game.MergeMinecraftJarsTask;
import me.roundaround.allay.game.ResolveGameLibrariesTask;
import me.roundaround.allay.sources.GenGameSourcesTask;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.runs.LoaderProfile.DecompileProfile;
import me.roundaround.allay.sources.GenPatchedGameSourcesTask;
import me.roundaround.allay.sources.LinemapGameJarTask;
import me.roundaround.allay.sources.LinkRuntimeSourcesTask;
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
 * Wires {@code genGameSources{Profile}} and {@code genPatchedGameSources}.
 *
 * <h2>Per-profile global cache</h2>
 *
 * The decompile step is isolated per {@link DecompileProfile} because
 * each loader needs a different decompiler configuration, but all three
 * decompile a MERGED client+server jar so the IDE sources carry
 * server-side classes on every loader:
 * <ul>
 *   <li>{@link DecompileProfile#NEOFORM NEOFORM} (NeoForge) — installertools
 *       joined jar through Vineflower + the vineflower-plugins pack
 *       (unfinal-params + {@code @OnlyIn}), the baseline NeoForge's loader
 *       patches were generated against.</li>
 *   <li>{@link DecompileProfile#FABRIC FABRIC} (Fabric) — Fabric's own
 *       stitch-merged jar ({@code @Environment}) through plain Vineflower,
 *       matching Fabric Loom.</li>
 *   <li>{@link DecompileProfile#VANILLA VANILLA} (Forge + the no-loader
 *       default) — installertools joined jar through plain Vineflower (no
 *       plugin pack): {@code final} params, no {@code @OnlyIn}, Forge's
 *       mcp_config baseline.</li>
 * </ul>
 *
 * <p>Each profile's decompile task is hoisted onto the root project and
 * cached at {@code {gradleUserHome}/caches/allay/game/sources/{mcVersion}/{profileId}/client.jar}.
 * A three-loader build runs three decompiles (one per profile).
 *
 * <h2>Project-local patched cache</h2>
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
        TaskProvider<LinemapGameJarTask> linemapGameJar =
                ensureLinemapRegistered(root, paths, version, profile, genGameSources);
        TaskProvider<LinkRuntimeSourcesTask> linkRuntimeSources =
                ensureRuntimeSourcesLinkRegistered(root, paths, version, profile, genGameSources);

        registerPatchedSourcesTask(project, genGameSources, linemapGameJar, linkRuntimeSources, version, profile);
    }

    /**
     * Idempotent registration of {@code linemapGameJar{Profile}} on the root
     * project: the stitch-merged jar with LineNumberTables rewritten onto the
     * decompiled sources (Loom's {@code -linemapped.jar}). Every consumer of
     * the Fabric game jar prefers it once it exists — see
     * {@link me.roundaround.allay.game.FabricGameJar}. Fabric only for now.
     */
    private static @Nullable TaskProvider<LinemapGameJarTask> ensureLinemapRegistered(
            Project root, GameCachePaths paths, String version, DecompileProfile profile,
            TaskProvider<GenGameSourcesTask> genGameSources) {
        if (profile != DecompileProfile.FABRIC) {
            return null;
        }
        TaskContainer tasks = root.getTasks();
        String taskName = "linemapGameJar" + profile.pascalCase();
        if (tasks.getNames().contains(taskName)) {
            return tasks.named(taskName, LinemapGameJarTask.class);
        }
        TaskProvider<MergeMinecraftJarsFabricTask> mergeJarsFabric =
                tasks.named("mergeMinecraftJarsFabric", MergeMinecraftJarsFabricTask.class);
        return tasks.register(taskName, LinemapGameJarTask.class, task -> {
            task.setGroup(AllayTaskGroups.SETUP);
            task.setDescription("Rewrite the merged game jar's line numbers onto the decompiled sources"
                    + " (debugger + mixin-target navigation land on the right line).");
            task.getGameJar().set(mergeJarsFabric.flatMap(MergeMinecraftJarsFabricTask::getJoinedJar));
            task.getSourcesJar().set(genGameSources.flatMap(GenGameSourcesTask::getSourcesJar));
            task.getLinemappedJar().fileValue(paths.joinedFabricLinemappedJar(version).toFile());
        });
    }

    /**
     * Idempotent registration of {@code linkGameSources{Profile}} on the root
     * project: drops the decompile output beside the raw game jar the runtime
     * classpath carries as a file dependency, named {@code <jar>-sources.jar},
     * which is the one place IntelliJ looks for a file dependency's sources.
     * Fabric only for now — its runtime jar is the shared-cache joined jar;
     * NeoForge / Forge run the loader install's binpatched jar, whose sibling
     * would need the install dir (AL-083 follow-up). Returns {@code null} when
     * the profile has no such jar.
     */
    private static @Nullable TaskProvider<LinkRuntimeSourcesTask> ensureRuntimeSourcesLinkRegistered(
            Project root, GameCachePaths paths, String version, DecompileProfile profile,
            TaskProvider<GenGameSourcesTask> genGameSources) {
        if (profile != DecompileProfile.FABRIC) {
            return null;
        }
        TaskContainer tasks = root.getTasks();
        String taskName = "linkGameSources" + profile.pascalCase();
        if (tasks.getNames().contains(taskName)) {
            return tasks.named(taskName, LinkRuntimeSourcesTask.class);
        }
        return tasks.register(taskName, LinkRuntimeSourcesTask.class, task -> {
            task.setGroup(AllayTaskGroups.SETUP);
            task.setDescription("Place the decompiled game sources next to the runtime game jars as "
                    + "<jar>-sources.jar so the IDE attaches them to the runtime library too.");
            task.getSourcesJar().set(genGameSources.flatMap(GenGameSourcesTask::getSourcesJar));
            // both the plain and the line-mapped jar: whichever the IDE currently wraps
            task.getSiblingSourcesJars().from(
                    sourcesSibling(paths.joinedFabricJar(version)).toFile(),
                    sourcesSibling(paths.joinedFabricLinemappedJar(version)).toFile());
        });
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
                            + profile.pascalCase() + " (" + profile.id() + " profile).");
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
            // Every profile decompiles a MERGED client+server jar so the IDE
            // sources carry server-side classes; only the merge tool and the
            // Vineflower config differ.
            if (profile == DecompileProfile.FABRIC) {
                // Fabric's own stitch-merged jar (@Environment), so the IDE
                // sources match the compile jar and match Fabric Loom.
                TaskProvider<MergeMinecraftJarsFabricTask> mergeJarsFabric =
                        tasks.named("mergeMinecraftJarsFabric", MergeMinecraftJarsFabricTask.class);
                task.getClientJar().set(mergeJarsFabric.flatMap(MergeMinecraftJarsFabricTask::getJoinedJar));
            } else {
                // NEOFORM (NeoForge) and VANILLA (Forge + no-loader default)
                // both decompile installertools' joined jar; NEOFORM adds the
                // plugin pack (@OnlyIn + unfinal params), VANILLA stays plain
                // Vineflower (final params, no @OnlyIn — Forge's mcp_config
                // baseline). Plain Vineflower ignores the merge's dist-manifest
                // sidecar, so VANILLA's client classes decompile byte-identically
                // to the old raw-client output (loader-patch context lines still
                // match) and only gain the server-only classes.
                TaskProvider<MergeMinecraftJarsTask> mergeJars =
                        tasks.named("mergeMinecraftJars", MergeMinecraftJarsTask.class);
                task.getClientJar().set(mergeJars.flatMap(MergeMinecraftJarsTask::getJoinedJar));
            }
            task.getLibraryJars().from(resolveLibraries.map(t ->
                    t.getLibrariesDirectory().get().getAsFileTree()
                            .matching(s -> s.include("**/*.jar"))));
            task.getVineflowerClasspath().from(vineflower);
            task.getSourcesJar().fileValue(paths.gameSourcesJar(version, profile.id()).toFile());
        });
    }

    private static Path sourcesSibling(Path jar) {
        String name = jar.getFileName().toString();
        return jar.resolveSibling(name.replaceFirst("\\.jar$", "") + "-sources.jar");
    }

    /**
     * Per-applying-project registration of {@code genPatchedGameSources}.
     * Reads from the profile-specific decompile output.
     */
    private void registerPatchedSourcesTask(
            Project project, TaskProvider<GenGameSourcesTask> genGameSources,
            @Nullable TaskProvider<LinemapGameJarTask> linemapGameJar,
            @Nullable TaskProvider<LinkRuntimeSourcesTask> linkRuntimeSources,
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
                    if (linemapGameJar != null) {
                        task.dependsOn(linemapGameJar);
                    }
                    if (linkRuntimeSources != null) {
                        task.dependsOn(linkRuntimeSources);
                    }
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
