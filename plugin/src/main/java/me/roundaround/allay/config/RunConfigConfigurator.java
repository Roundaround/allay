package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.RuleEvaluator;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.process.CommandLineArgumentProvider;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

/**
 * Registers the canonical {@code runClient} / {@code runServer}
 * {@link JavaExec} tasks for the configured loader (SPEC §5.16). IDE-
 * specific writers (IntelliJ XML, Eclipse {@code .launch}, VS Code
 * {@code launch.json}) and the per-variant + DevLogin sibling configs
 * are deferred to follow-ups; the {@code JavaExec} form is the
 * canonical one and is always present so {@code ./gradlew runClient}
 * works in any environment regardless of IDE detection.
 */
public final class RunConfigConfigurator implements Configurator {

    private final AllayProperties properties;

    public RunConfigConfigurator(AllayProperties properties) {
        this.properties = properties;
    }

    @Override
    public void apply(Project project) {
        LoaderProfile loader = LoaderProfile.FABRIC;

        Path cacheRoot = project.getGradle().getGradleUserHomeDir().toPath()
                .resolve("caches/allay/game");
        GameCachePaths paths = GameCachePaths.under(cacheRoot);
        String version = properties.minecraftVersion.get();
        String currentOs = RuleEvaluator.OsInfo.current().name();

        File runDir = new File(project.getProjectDir(), "run");
        Path nativesDir = paths.nativesDir(version, currentOs);
        Path assetsDir = cacheRoot.resolve("assets");

        TaskProvider<Task> assembleTask = project.getTasks().named("assemble");
        TaskProvider<Task> fetchAssetsTask = project.getTasks().named("fetchAssets");
        TaskProvider<Task> extractNativesTask = project.getTasks().named("extractNatives");

        SourceSet mainSourceSet = project.getExtensions()
                .getByType(JavaPluginExtension.class)
                .getSourceSets()
                .getByName(SourceSet.MAIN_SOURCE_SET_NAME);

        project.getTasks().register("runClient", JavaExec.class, task -> {
            task.setGroup("Allay");
            task.setDescription("Launches the Minecraft client (" + loader.id() + " loader).");
            task.dependsOn(assembleTask, fetchAssetsTask, extractNativesTask);
            task.getMainClass().set(loader.clientMainClass());
            task.classpath(
                    mainSourceSet.getOutput(),
                    project.getConfigurations().getByName("runtimeClasspath"));
            task.setWorkingDir(runDir);
            task.jvmArgs("-Xmx2G", "-Dfabric.development=true");
            task.getJvmArgumentProviders().add(new NativesPathArgs(nativesDir));
            task.getArgumentProviders().add(new ClientProgramArgs(runDir, version, assetsDir));

            // run/ doesn't exist on a fresh checkout; create it before launch so the
            // working-dir and --gameDir args resolve.
            task.doFirst("createRunDir", t -> ensureExists(runDir));
        });

        project.getTasks().register("runServer", JavaExec.class, task -> {
            task.setGroup("Allay");
            task.setDescription("Launches the Minecraft server (" + loader.id() + " loader).");
            task.dependsOn(assembleTask, fetchAssetsTask, extractNativesTask);
            task.getMainClass().set(loader.serverMainClass());
            task.classpath(
                    mainSourceSet.getOutput(),
                    project.getConfigurations().getByName("runtimeClasspath"));
            task.setWorkingDir(runDir);
            task.jvmArgs("-Xmx2G", "-Dfabric.development=true");
            task.getJvmArgumentProviders().add(new NativesPathArgs(nativesDir));
            task.args("--nogui");

            task.doFirst("createRunDir", t -> ensureExists(runDir));
        });
    }

    private static void ensureExists(File dir) {
        if (!dir.exists() && !dir.mkdirs()) {
            throw new RuntimeException("Could not create run directory: " + dir);
        }
    }

    /**
     * Native library path for the JVM. Wrapped as a named class rather than
     * a lambda so it serializes cleanly into the configuration cache.
     */
    private static final class NativesPathArgs implements CommandLineArgumentProvider {
        private final Path nativesDir;

        NativesPathArgs(Path nativesDir) {
            this.nativesDir = nativesDir;
        }

        @Override
        public Iterable<String> asArguments() {
            return List.of("-Djava.library.path=" + nativesDir.toAbsolutePath());
        }
    }

    /**
     * Minecraft client program args. {@code assetIndex} is set to the
     * configured {@code minecraft_version} as an approximation — for older
     * MC versions the launcher's assetIndex.id can differ (1.20.1 → "5"),
     * but for 26.1+ they typically match. A future revision will read the
     * actual value from version metadata at task execution time.
     */
    private static final class ClientProgramArgs implements CommandLineArgumentProvider {
        private final File runDir;
        private final String version;
        private final Path assetsDir;

        ClientProgramArgs(File runDir, String version, Path assetsDir) {
            this.runDir = runDir;
            this.version = version;
            this.assetsDir = assetsDir;
        }

        @Override
        public Iterable<String> asArguments() {
            return List.of(
                    "--gameDir", runDir.getAbsolutePath(),
                    "--assetIndex", version,
                    "--assetsDir", assetsDir.toAbsolutePath().toString(),
                    "--username", "Player",
                    "--accessToken", "0",
                    "--versionType", "release",
                    "--version", version);
        }
    }
}
