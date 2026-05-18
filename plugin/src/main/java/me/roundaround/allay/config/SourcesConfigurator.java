package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.game.FetchGameJarsTask;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.ResolveGameLibrariesTask;
import me.roundaround.allay.sources.GenGameSourcesTask;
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
    private static final String VINEFLOWER_COORDINATES = "org.vineflower:vineflower:1.11.1";

    /** Name of the Configuration the {@code vineflower} dep is added to. */
    private static final String VINEFLOWER_CONFIGURATION = "vineflower";

    /** Repository name on the root project — used for the idempotency guard. */
    private static final String VINEFLOWER_REPOSITORY_NAME = "AllayVineflower";

    private final AllayProperties properties;

    public SourcesConfigurator(AllayProperties properties) {
        this.properties = properties;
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

        if (root.getRepositories().findByName(VINEFLOWER_REPOSITORY_NAME) == null) {
            root.getRepositories().mavenCentral(r -> {
                r.setName(VINEFLOWER_REPOSITORY_NAME);
                r.content(c -> c.includeGroup("org.vineflower"));
            });
        }
    }

    /**
     * Idempotent registration of {@code genGameSources} on the root
     * project. Wired to {@code fetchGameJars}'s client JAR output +
     * {@code resolveGameLibraries}'s downloaded library JARs (both
     * already hoisted onto the root by GameArtifactConfigurator).
     */
    private static TaskProvider<GenGameSourcesTask> ensureGenGameSourcesRegistered(
            Project root, GameCachePaths paths, String version) {
        TaskContainer tasks = root.getTasks();
        if (tasks.getNames().contains("genGameSources")) {
            return tasks.named("genGameSources", GenGameSourcesTask.class);
        }
        TaskProvider<FetchGameJarsTask> fetchGameJars = tasks.named("fetchGameJars", FetchGameJarsTask.class);
        TaskProvider<ResolveGameLibrariesTask> resolveLibraries =
                tasks.named("resolveGameLibraries", ResolveGameLibrariesTask.class);
        Configuration vineflower = root.getConfigurations().getByName(VINEFLOWER_CONFIGURATION);

        return tasks.register("genGameSources", GenGameSourcesTask.class, task -> {
            task.getClientJar().set(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile));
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
                    task.getRawSourcesJar().set(genGameSources.flatMap(GenGameSourcesTask::getSourcesJar));
                    task.getSourceRoots().from(project.provider(main.getJava()::getSrcDirs));
                    task.getPatchedSourcesJar().fileValue(patchedJar);
                    task.getReportDir().set(new File(patchedDir, "report"));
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
