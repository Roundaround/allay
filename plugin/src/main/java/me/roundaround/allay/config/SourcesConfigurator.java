package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.MergeMinecraftJarsTask;
import me.roundaround.allay.game.ResolveGameLibrariesTask;
import me.roundaround.allay.sources.GenGameSourcesTask;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.sources.GenPatchedGameSourcesTask;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskContainer;
import org.gradle.api.tasks.TaskProvider;

import java.io.File;
import java.nio.file.Path;

/**
 * Wires AL-011 ({@code genGameSources}) and AL-012
 * ({@code genPatchedGameSources}).
 *
 * <h2>AL-011: shared global cache</h2>
 *
 * {@code genGameSources} is hoisted onto the root project — same shape
 * {@link GameArtifactConfigurator} uses for {@code fetchGameJars} et al.
 * The decompile output ({@code {gameCache}/sources/{version}/client.jar})
 * is keyed by Minecraft version and the cache is shared across every
 * Allay-using project on the machine, so a multi-loader build's three
 * loader subprojects collapse to ONE decompile pass.
 *
 * <p>Vineflower's classpath is resolved through a dedicated
 * {@code vineflower} configuration on the root project — keeps the
 * decompiler's own deps off the plugin's runtime classpath and off the
 * consumer's compileClasspath. The dep is added with Maven Central as
 * a resolution-only repository, scoped to that configuration via a
 * content filter so the repo doesn't widen the consumer's overall
 * resolution surface.
 *
 * <h2>AL-012: project-local patched cache</h2>
 *
 * {@code genPatchedGameSources} is registered per-applying-project
 * (no hoist) because the patches are derived from THIS project's
 * source tree — every consumer mod has different injections + class
 * tweakers. Output lands in the per-project Allay cache at
 * {@code {projectDir}/.gradle/allay/sources/{version}/client-patched-sources.jar}.
 *
 * <p>Both tasks are always registered; both no-op in CI when no
 * consumer invokes them (Allay's general "tasks exist for surfacing"
 * principle).
 */
public final class SourcesConfigurator implements Configurator {

    /**
     * Vineflower coordinate. Hard-coded rather than pulled from the
     * version catalog: the catalog is plugin-build scope, and Vineflower
     * is resolved at the consumer's build time against the consumer's
     * configuration. Bump when a Vineflower release fixes a relevant
     * decompile bug.
     */
    private static final String VINEFLOWER_COORDINATES = "org.vineflower:vineflower:1.11.2";

    /**
     * NeoForged's Vineflower SPI plugin pack. Two plugins ship inside:
     *
     * <ul>
     *   <li><strong>Unfinal Parameters</strong> — strips {@code final}
     *       from method parameters in Vineflower's emitted source.
     *       Default-on via {@code -unfinal-params=1}. <strong>This is
     *       what makes the loader source-patch pipeline work</strong>
     *       — NeoForge and Forge generate their {@code patches/**}
     *       against a {@code final}-free baseline, and without this
     *       plugin every concrete-method patch (where Mojang's
     *       MethodParameters attribute carries {@code ACC_FINAL}) fails
     *       to match Vineflower's default output.</li>
     *   <li><strong>Add OnlyIn Annotations</strong> — adds
     *       {@code @OnlyIn(CLIENT/SERVER)} annotations to classes based
     *       on joined-jar manifest metadata. Default-on via
     *       {@code -add-onlyin=1}. Requires a joined client+server JAR
     *       (and a sidecar dist-manifest) to function; with the raw
     *       client JAR alone the plugin no-ops, which is acceptable for
     *       AL-011's IDE-attach use case but means patches with
     *       {@code @OnlyIn} context lines will fail until Allay merges
     *       client+server before decompile.</li>
     * </ul>
     *
     * <p>Plugins are discovered by Vineflower via {@code ServiceLoader}
     * from anything carrying a {@code Plugin} SPI entry on its
     * decompile classpath, so the only wiring required is putting this
     * JAR onto the {@code vineflower} configuration. Coordinate
     * pinned to match the version NeoForm 26.1.2-1's
     * {@code config.json} declares on its own decompile classpath, so
     * Allay's decompile output is bit-equivalent to what NFRT produces
     * (modulo the joined-jar input that {@code @OnlyIn} needs).
     */
    private static final String VINEFLOWER_PLUGINS_COORDINATES =
            "net.neoforged:vineflower-plugins:0.1.5";

    /** Name of the Configuration the {@code vineflower} dep is added to. */
    private static final String VINEFLOWER_CONFIGURATION = "vineflower";

    /** Repository name on the root project — used for the idempotency guard. */
    private static final String VINEFLOWER_REPOSITORY_NAME = "AllayVineflower";

    /**
     * NeoForged Maven hosts {@link #VINEFLOWER_PLUGINS_COORDINATES} —
     * the plugin pack isn't on Maven Central. Scoped to the
     * {@code net.neoforged} group so the repository registration
     * doesn't widen the consumer's overall resolution surface.
     */
    private static final String NEOFORGED_REPOSITORY_NAME = "AllayNeoForgedVineflowerPlugins";
    private static final String NEOFORGED_REPOSITORY_URL = "https://maven.neoforged.net/releases/";

    private final AllayProperties properties;
    private final @org.jetbrains.annotations.Nullable LoaderProfile activeLoader;

    public SourcesConfigurator(AllayProperties properties) {
        this(properties, null);
    }

    public SourcesConfigurator(AllayProperties properties,
                               @org.jetbrains.annotations.Nullable LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        Project root = project.getRootProject();
        Path gameCacheRoot = root.getGradle().getGradleUserHomeDir().toPath().resolve("caches/allay/game");
        GameCachePaths paths = GameCachePaths.under(gameCacheRoot);
        String version = properties.minecraftVersion.get();

        ensureVineflowerConfiguration(root);
        TaskProvider<GenGameSourcesTask> genGameSources = ensureGenGameSourcesRegistered(root, paths, version);

        registerPatchedSourcesTask(project, genGameSources, version);
    }

    /**
     * Idempotent registration of the {@code vineflower} configuration
     * on the root project. The first applying subproject adds the dep +
     * a Maven Central repo scoped to the {@code org.vineflower} group;
     * later siblings find the configuration already in place.
     *
     * <p>Maven Central is added with a content filter so the repository
     * doesn't widen the consumer's overall resolution surface — only
     * deps from {@code org.vineflower} can resolve here. SPEC §5.1
     * already lists Maven Central among Allay-managed repos, but we
     * keep this dep self-contained because Vineflower is the sole
     * consumer of the {@code vineflower} configuration and locking
     * resolution to the one group reduces the blast radius of any
     * future repository policy change.
     */
    private static void ensureVineflowerConfiguration(Project root) {
        if (root.getConfigurations().findByName(VINEFLOWER_CONFIGURATION) != null) {
            return;
        }
        root.getConfigurations().create(VINEFLOWER_CONFIGURATION, cfg -> {
            cfg.setCanBeConsumed(false);
            cfg.setCanBeResolved(true);
            cfg.setDescription(
                    "Vineflower decompiler classpath for `genGameSources` (AL-011). "
                            + "Resolves at task time so the plugin's own runtime classpath stays clean.");
        });
        root.getDependencies().add(VINEFLOWER_CONFIGURATION, VINEFLOWER_COORDINATES);
        // dependency: drops `final` from method parameters in
        // Vineflower's emitted source so loader patches apply cleanly.
        // Discovery is purely classpath-side (Vineflower's ServiceLoader);
        // no flag toggle needed beyond the defaults.
        root.getDependencies().add(VINEFLOWER_CONFIGURATION, VINEFLOWER_PLUGINS_COORDINATES);

        if (root.getRepositories().findByName(VINEFLOWER_REPOSITORY_NAME) == null) {
            root.getRepositories().mavenCentral(r -> {
                r.setName(VINEFLOWER_REPOSITORY_NAME);
                r.content(c -> c.includeGroup("org.vineflower"));
            });
        }
        if (root.getRepositories().findByName(NEOFORGED_REPOSITORY_NAME) == null) {
            root.getRepositories().maven(r -> {
                r.setName(NEOFORGED_REPOSITORY_NAME);
                r.setUrl(NEOFORGED_REPOSITORY_URL);
                // includeGroupAndSubgroups so this repo serves both
                // `net.neoforged:vineflower-plugins:*` and the deeper
                // `net.neoforged.installertools:installertools:*` (used
                // by MergeMinecraftJarsTask for's joined-jar
                // input). includeGroup alone only matches the exact
                // string and would miss subgroups.
                r.content(c -> c.includeGroupAndSubgroups("net.neoforged"));
            });
        }
    }

    /**
     * Idempotent registration of {@code genGameSources} on the root
     * project. Wired to {@code mergeMinecraftJars}'s joined JAR output
     * + {@code resolveGameLibraries}'s downloaded library JARs.
     */
    private static TaskProvider<GenGameSourcesTask> ensureGenGameSourcesRegistered(
            Project root, GameCachePaths paths, String version) {
        TaskContainer tasks = root.getTasks();
        String genName = "genGameSources";
        if (tasks.getNames().contains(genName)) {
            return tasks.named(genName, GenGameSourcesTask.class);
        }
        //: genGameSources now decompiles the joined client+server
        // JAR from `mergeMinecraftJars` (also root-hoisted, registered by
        // GameArtifactConfigurator) rather than the raw client JAR. The
        // dist-manifest the merge step writes is what lets vineflower-
        // plugins' `add-onlyin` plugin attribute @OnlyIn annotations the
        // loader patches expect in context. Input naming kept as
        // `clientJar` for now to avoid a property rename ripple; the
        // JAR being passed is semantically the merged artifact.
        TaskProvider<MergeMinecraftJarsTask> mergeJars =
                tasks.named("mergeMinecraftJars",
                        MergeMinecraftJarsTask.class);
        TaskProvider<ResolveGameLibrariesTask> resolveLibraries =
                tasks.named("resolveGameLibraries",
                        ResolveGameLibrariesTask.class);
        Configuration vineflower = root.getConfigurations().getByName(VINEFLOWER_CONFIGURATION);

        return tasks.register(genName, GenGameSourcesTask.class, task -> {
            task.getClientJar().set(mergeJars.flatMap(MergeMinecraftJarsTask::getJoinedJar));
            task.getLibraryJars().from(resolveLibraries.map(t ->
                    t.getLibrariesDirectory().get().getAsFileTree()
                            .matching(s -> s.include("**/*.jar"))));
            task.getVineflowerClasspath().from(vineflower);
            task.getSourcesJar().fileValue(paths.gameSourcesJar(version).toFile());
        });
    }

    /**
     * Per-applying-project registration of {@code genPatchedGameSources}.
     * No hoist — every consumer's source tree drives a different patch
     * plan, so a multi-loader build genuinely needs one task per
     * loader subproject.
     */
    private void registerPatchedSourcesTask(
            Project project, TaskProvider<GenGameSourcesTask> genGameSources, String version) {
        // SPEC §5.18.2 — naming follows Loom's `<jarbase>-sources.jar`
        // convention. The compile-classpath JAR is `client.jar`, so the
        // sources sibling is `client-sources.jar`. The directory is a
        // per-project shadow of the shared game cache (per-project
        // because the patches reflect THIS project's @InjectedInterface
        // + .classtweaker), pre-positioned so AL-015's eventual patched
        // bytecode JAR can land here alongside as `client.jar` and the
        // sibling convention becomes a true single-directory pair.
        File patchedDir = new File(project.getProjectDir(), ".gradle/allay/game/versions/" + version);
        File patchedJar = new File(patchedDir, "client-sources.jar");

        JavaPluginExtension javaExt = project.getExtensions().getByType(JavaPluginExtension.class);
        SourceSet main = javaExt.getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME);

        TaskProvider<GenPatchedGameSourcesTask> patchedTask = project.getTasks().register(
                "genPatchedGameSources", GenPatchedGameSourcesTask.class, task -> {
                    task.setGroup(AllayTaskGroups.SETUP);
                    task.setDescription("Generate patched MC sources JAR with consumer interface injections + class tweaker directives applied.");
                    task.getRawSourcesJar().set(genGameSources.flatMap(GenGameSourcesTask::getSourcesJar));
                    task.getSourceRoots().from(project.provider(main.getJava()::getSrcDirs));
                    task.getPatchedSourcesJar().fileValue(patchedJar);
                    task.getReportDir().set(new File(patchedDir, "report"));
                    task.getStripDistMarkerAnnotations().convention(
                            activeLoader != LoaderProfile.NEOFORGE);
                });

        // SPEC §5.17.1 — consumer authors `.classtweaker` at
        // src/main/resources/{modId}.classtweaker. Resolution runs at
        // afterEvaluate so the source-set's resource dirs are final
        // (a consumer's build.gradle may have added extras). Registered
        // at apply time, not inside the task-realization callback,
        // because Gradle forbids scheduling afterEvaluate work from
        // inside lazy task creation (the project may already be
        // post-evaluate by the time the task realizes).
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
