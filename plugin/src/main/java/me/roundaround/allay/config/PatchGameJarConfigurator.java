package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.MergeMinecraftJarsFabricTask;
import me.roundaround.allay.game.MergeMinecraftJarsTask;
import me.roundaround.allay.gamepatch.PatchGameJarForInjectionTask;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.runs.LoaderProfile.DecompileProfile;
import me.roundaround.allay.sources.LinemapGameJarTask;
import org.gradle.api.Project;
import org.gradle.api.file.RegularFile;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskContainer;
import org.gradle.api.tasks.TaskProvider;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Registers {@code patchGameJarForInjection} and wires its output onto
 * the consumer's {@code compileOnly} classpath. Pairs with
 * {@link GameArtifactConfigurator}'s split client-JAR wiring: the raw
 * Mojang JAR stays on {@code runtimeOnly} (loader applies tweaks at
 * class load), the patched JAR goes on {@code compileOnly} so the Java
 * compiler sees the modified contracts.
 *
 * <h2>Why on compileOnly only</h2>
 *
 * Mimics Fabric Loom's split. The Java compiler reads class
 * signatures for type checking; widening a private method to public
 * or adding an interface to a class's interfaces[] is exactly the
 * compile-time view consumer code needs (no more
 * {@code ((Hookable) widget).getBounds()} cast). The runtime loader
 * does the equivalent transformation at class load, against the
 * unpatched bytecode — pre-patching the runtime JAR would either be
 * redundant (idempotent re-application) or risk duplicate-interface
 * insertion depending on the loader's transformer. Compile-only keeps
 * the surface narrow.
 *
 * <h2>Always registered</h2>
 *
 * The task ships with every Allay-applied project (no feature flag).
 * Projects with neither {@code @InjectedInterface} declarations nor a
 * {@code .classtweaker} source emit a byte-copy of the raw JAR — same
 * input → same output, the cache invalidates only when actual edits
 * change. Task validation overhead for the empty-plan case is
 * negligible compared to {@code fetchGameJars} (network) and
 * {@code resolveGameLibraries} (network) that the task depends on.
 */
public final class PatchGameJarConfigurator implements Configurator {

    private final AllayProperties properties;
    private final @Nullable LoaderProfile activeLoader;

    public PatchGameJarConfigurator(AllayProperties properties) {
        this(properties, null);
    }

    public PatchGameJarConfigurator(AllayProperties properties, @Nullable LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        String version = properties.minecraftVersion.get();
        File outDir = new File(project.getProjectDir(), ".gradle/allay/game/versions/" + version);
        File outJar = new File(outDir, "client.jar");

        JavaPluginExtension javaExt = project.getExtensions().getByType(JavaPluginExtension.class);
        SourceSet main = javaExt.getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME);

        // Every loader compiles against its decompile profile's merged jar: Fabric
        // its stitch merge (@Environment, matching Loom), NeoForge / Forge
        // installertools' joined jar with the classes whose API the loader changes
        // taken from the install's patched jar (the rest keep the merged jar's line
        // numbers). The line-mapped twin is patched instead once allaySetup has
        // produced it; mustRunAfter (not dependsOn) keeps a fresh clone from decompiling.
        DecompileProfile profile = activeLoader != null
                ? activeLoader.decompileProfile()
                : DecompileProfile.VANILLA;
        TaskContainer rootTasks = project.getRootProject().getTasks();
        Provider<RegularFile> mergedJar = profile == DecompileProfile.FABRIC
                ? rootTasks.named("mergeMinecraftJarsFabric", MergeMinecraftJarsFabricTask.class)
                        .flatMap(MergeMinecraftJarsFabricTask::getJoinedJar)
                : rootTasks.named("mergeMinecraftJars", MergeMinecraftJarsTask.class)
                        .flatMap(MergeMinecraftJarsTask::getJoinedJar);
        GameCachePaths paths = GameCachePaths.under(
                project.getGradle().getGradleUserHomeDir().toPath().resolve("caches/allay/game"));

        TaskProvider<PatchGameJarForInjectionTask> patchTask = project.getTasks().register(
                "patchGameJarForInjection", PatchGameJarForInjectionTask.class, task -> {
                    task.setGroup(AllayTaskGroups.SETUP);
                    task.setDescription("Patch the joined MC JAR with consumer interface injections + class tweaker directives.");
                    task.mustRunAfter(rootTasks.withType(LinemapGameJarTask.class));
                    task.getRawClientJar().set(mergedJar);
                    task.getLinemappedClientJar().from(paths.joinedLinemappedJar(version, profile.id()).toFile());
                    task.getSourceRoots().from(project.provider(() -> userAuthoredSourceDirs(project, main)));
                    task.getPatchedJar().fileValue(outJar);
                    if (activeLoader != null
                            && LoaderInstallConfigurator.installProducesPatchedMinecraftJar(activeLoader)) {
                        String loaderVersion = properties.resolvedLoaderVersion().get();
                        Path installDir = LoaderInstallConfigurator.installCacheRoot(
                                project.getGradle().getGradleUserHomeDir().toPath(),
                                activeLoader.id(), loaderVersion, version);
                        task.dependsOn(LoaderInstallConfigurator.INSTALL_PRODUCTION_LOADER_CLIENT_TASK);
                        task.getLoaderPatchedJar().fileValue(installDir.resolve(
                                LoaderInstallConfigurator.patchedMinecraftJarRelativePath(
                                        activeLoader, loaderVersion, version)).toFile());
                    }
                });

        // Auto-detect the consumer's `.classtweaker` source — same
        // afterEvaluate resolution SourcesConfigurator uses for
        // genPatchedGameSources. Registered at apply time so the
        // afterEvaluate runs before the project finalizes, and the
        // returned TaskProvider's configure block doesn't try to
        // schedule afterEvaluate from inside lazy task realization
        // (Gradle forbids that).
        project.afterEvaluate(p -> {
            String modId = properties.modId.getOrNull();
            if (modId != null) {
                for (File resourcesDir : main.getResources().getSrcDirs()) {
                    File candidate = new File(resourcesDir, modId + ".classtweaker");
                    if (candidate.isFile()) {
                        patchTask.configure(t -> t.getClassTweakerSource().set(candidate));
                        break;
                    }
                }
            }
            // compileOnly wiring of the patched JAR is handled by
            // GameSourceAttachConfigurator via a local Maven repo
            // (enables IntelliJ source attachment).
        });
    }

    /**
     * Filter {@code main.java.srcDirs} down to user-authored locations.
     * Any srcDir whose path lies under {@code {buildDir}} (THIS subproject's
     * OR the root project's) is generated by another Allay task
     * ({@code generateConstants} / {@code generateBundleInfo}) and would
     * force an undeclared inter-task dependency if it appeared in this
     * task's {@code @InputFiles}. Generated sources never carry
     * {@code @InjectedInterface} declarations, so excluding them is
     * also semantically correct.
     *
     * <p>The root-project carve-out is for umbrella mode: the
     * umbrella's {@code generateConstants} task writes
     * {@code {umbrella}/build/generated/sources/java/constants-common} and
     * each loader subproject's main source set picks it up via srcDir. That
     * dir is under the UMBRELLA's buildDir, not the subproject's, so a
     * filter that only checks {@code project.getLayout().getBuildDirectory()}
     * misses it and Gradle's task validator fires
     * ("uses output of task ':generateConstants' without declaring a dep").
     */
    private static List<File> userAuthoredSourceDirs(Project project, SourceSet main) {
        File subprojectBuildDir = project.getLayout().getBuildDirectory().getAsFile().get();
        File rootBuildDir = project.getRootProject().getLayout().getBuildDirectory().getAsFile().get();
        String subprojectBuildPath = subprojectBuildDir.getAbsolutePath();
        String rootBuildPath = rootBuildDir.getAbsolutePath();
        List<File> result = new ArrayList<>();
        for (File dir : main.getJava().getSrcDirs()) {
            String dirPath = dir.getAbsolutePath();
            if (dirPath.startsWith(subprojectBuildPath) || dirPath.startsWith(rootBuildPath)) {
                continue;
            }
            result.add(dir);
        }
        return result;
    }
}
