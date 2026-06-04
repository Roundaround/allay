package me.roundaround.allay.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.annotations.ProcessAnnotationsTask;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.GameTestExtension;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.UnknownTaskException;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.process.CommandLineArgumentProvider;

import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Wires the two game-test launch tasks {@code runClientTest} and
 * {@code runGameTest}. {@link RunConfigConfigurator} already registered both as
 * plain {@code runClient}/{@code runServer}-shaped {@link JavaExec} tasks (same
 * classpath, same loader launch, mod loaded). This configurator layers the
 * test concern on top, in {@code afterEvaluate}, so the launch machinery stays
 * owned by {@link RunConfigConfigurator} and isn't duplicated:
 *
 * <ul>
 *   <li>Re-groups them under {@link AllayTaskGroups#TEST} with a test-specific
 *       description.</li>
 *   <li>Adds a {@link GameTestJvmArgs} provider that, at task-execution time,
 *       reads the {@code processAnnotations} scan JSON ({@code clientGameTests}
 *       / {@code serverGameTests} arrays) and emits the {@code -Dtrove.gametest.*}
 *       system properties trove-gametest reads at startup to take over the run,
 *       execute the discovered test classes, write a JUnit-XML report, and exit
 *       with a pass/fail status code (which fails the Gradle build via JavaExec's
 *       default non-zero-exit handling).</li>
 *   <li>Adds the {@code dependsOn(processAnnotations)} edge so the scan JSON
 *       exists before launch.</li>
 *   <li>Disables a task when its half of the {@code allay { gametest { … } }}
 *       DSL is off (or game testing is disabled entirely).</li>
 * </ul>
 *
 * <p>Registered immediately after {@link DatagenConfigurator} in {@code AllayPlugin}'s
 * main configurator list, so — like {@code runData} — it is automatically absent
 * in umbrella / {@code allayDisabled} / loader-neutral-library modes.
 *
 * <p>Config-cache safety mirrors {@link DatagenConfigurator}: {@link GameTestJvmArgs}
 * is a {@link Serializable} {@link CommandLineArgumentProvider} that captures
 * only CC-safe state (a {@link File}-yielding {@link Provider} and strings) and
 * reads the scan JSON lazily at task time.
 */
public final class GameTestConfigurator implements Configurator {

    static final String RUN_CLIENT_TEST_TASK = "runClientTest";
    static final String RUN_GAME_TEST_TASK = "runGameTest";

    /** Source set holding the consumer's {@code @ClientGameTest}/{@code @ServerGameTest} classes. */
    static final String GAMETEST_SOURCE_SET = "gametest";

    /** Scan-output location AnnotationsConfigurator pins (kept in sync with it). */
    private static final String SCAN_OUTPUT_PATH = "allay/annotations/out.json";

    private final AllayProperties properties;

    public GameTestConfigurator(AllayProperties properties) {
        this.properties = properties;
    }

    @Override
    public void apply(Project project) {
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);
        GameTestExtension gametest = extension.getGametest();

        // The gametest source set + its configurations are created at apply
        // time (NOT afterEvaluate) so the consumer's `dependencies { … }` block
        // can declare `gametestImplementation("…:trove-gametest")`. createSourceSet
        // defaults true; when a consumer sets it false the source set stays
        // present but inert — afterEvaluate skips its scan/classpath wiring and
        // the main-source-set scan is used instead. The test framework is a
        // gametest-scope dep, NEVER libBundle, so it is never shaded into the
        // shipped mod jar.
        SourceSet gametestSourceSet = createGameTestSourceSet(project);

        Provider<File> scanResultFile = project.getLayout().getBuildDirectory()
                .file(SCAN_OUTPUT_PATH)
                .map(rf -> rf.getAsFile());

        File reportRoot = new File(new File(project.getProjectDir(), "run"), "test-results");

        // processAnnotations is registered by AnnotationsConfigurator, which
        // applies LATER than this configurator in AllayPlugin's list — defer the
        // named() lookup + all task configuration into afterEvaluate, by which
        // point every configurator (RunConfigConfigurator's task registration,
        // AnnotationsConfigurator's processAnnotations) has run.
        project.afterEvaluate(p -> {
            TaskProvider<Task> processAnnotations;
            try {
                processAnnotations = p.getTasks().named("processAnnotations");
            } catch (UnknownTaskException ex) {
                processAnnotations = null;
            }

            boolean enabled = gametest.getEnabled().get();
            boolean createSourceSet = gametest.getCreateSourceSet().get();
            String username = gametest.getUsername().get();
            int timeout = gametest.getTimeoutSeconds().get();

            // Fold a shared common/src/gametest/java tree into the gametest
            // source set (multi-loader consumers keep loader-neutral tests in
            // common/), mirroring CommonSourcesConfigurator for main.
            if (createSourceSet) {
                attachCommonGameTestSources(p, gametestSourceSet);
                // Make the build-time scan see the gametest classes so the
                // @ClientGameTest/@ServerGameTest FQNs land in out.json. The
                // gametest source set must carry NO @Mixin/@Entrypoint (those
                // would leak into the consumer's manifest) — tests are plain
                // classes. compileGametestJava must run before the scan.
                if (processAnnotations != null) {
                    processAnnotations.configure(task -> {
                        if (task instanceof ProcessAnnotationsTask pat) {
                            pat.getProjectClasses().from(gametestSourceSet.getOutput().getClassesDirs());
                        }
                        task.dependsOn(gametestSourceSet.getClassesTaskName());
                    });
                }
            }

            configureTestTask(p, RUN_CLIENT_TEST_TASK, "client",
                    "Launches the Minecraft client and runs every @ClientGameTest "
                            + "end-to-end (real window), then exits with a pass/fail status.",
                    new File(reportRoot, "clienttest"),
                    scanResultFile, "clientGameTests", username, timeout,
                    enabled && gametest.getEnableClientTests().get(),
                    createSourceSet ? gametestSourceSet : null,
                    processAnnotations);

            configureTestTask(p, RUN_GAME_TEST_TASK, "server",
                    "Runs every @ServerGameTest headless via a GameTestServer, "
                            + "then exits with a pass/fail status.",
                    new File(reportRoot, "gametest"),
                    scanResultFile, "serverGameTests", username, timeout,
                    enabled && gametest.getEnableServerTests().get(),
                    createSourceSet ? gametestSourceSet : null,
                    processAnnotations);
        });
    }

    /**
     * Creates the {@code gametest} source set and its {@code gametestImplementation}
     * / {@code gametestRuntimeOnly} configurations, wiring the source set's
     * compile + runtime classpath off the main source set so tests see the
     * consumer's mod classes, the (Allay-provided) Minecraft classpath, and
     * the libBundle libraries — plus whatever the consumer declares on
     * {@code gametestImplementation} (notably {@code trove-gametest}).
     *
     * <p>Returns the created source set. No-op-safe: if Allay's java-library
     * plugin isn't applied (a bare unit-test fixture project), the
     * JavaPluginExtension lookup throws and the caller is in a context that
     * never registered the run tasks anyway.
     */
    private SourceSet createGameTestSourceSet(Project project) {
        JavaPluginExtension java = project.getExtensions().getByType(JavaPluginExtension.class);
        SourceSetContainer sourceSets = java.getSourceSets();
        SourceSet main = sourceSets.getByName(SourceSet.MAIN_SOURCE_SET_NAME);

        SourceSet gametest = sourceSets.create(GAMETEST_SOURCE_SET, ss -> {
            ss.setCompileClasspath(ss.getCompileClasspath()
                    .plus(main.getOutput())
                    .plus(main.getCompileClasspath()));
            ss.setRuntimeClasspath(ss.getOutput()
                    .plus(main.getOutput())
                    .plus(ss.getRuntimeClasspath())
                    .plus(main.getRuntimeClasspath()));
        });

        // gametestImplementation extends the main implementation scope (so
        // tests see the mod's own deps) and gametestRuntimeOnly extends
        // runtimeOnly, matching how Gradle's `test` source set chains.
        Configuration gametestImpl = project.getConfigurations().getByName(
                gametest.getImplementationConfigurationName());
        Configuration gametestRuntimeOnly = project.getConfigurations().getByName(
                gametest.getRuntimeOnlyConfigurationName());
        Configuration impl = project.getConfigurations().findByName(
                main.getImplementationConfigurationName());
        Configuration runtimeOnly = project.getConfigurations().findByName(
                main.getRuntimeOnlyConfigurationName());
        if (impl != null) {
            gametestImpl.extendsFrom(impl);
        }
        if (runtimeOnly != null) {
            gametestRuntimeOnly.extendsFrom(runtimeOnly);
        }
        return gametest;
    }

    /**
     * Attach {@code {parent}/{commonSourcesDir}/src/gametest/java} (+ resources)
     * to the gametest source set when this is a per-loader subproject under an
     * Allay umbrella — the loader-neutral analog of
     * {@link CommonSourcesConfigurator} for the gametest tree. Existence-based:
     * a no-op when the directory is absent.
     */
    private void attachCommonGameTestSources(Project project, SourceSet gametest) {
        Project parent = project.getParent();
        if (parent == null) {
            return;
        }
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);
        String dirName = extension.getCommonSourcesDir().getOrElse("");
        if (dirName.isEmpty()) {
            return;
        }
        File commonRoot = new File(parent.getProjectDir(), dirName);
        File javaSrc = new File(commonRoot, "src/gametest/java");
        File resourcesSrc = new File(commonRoot, "src/gametest/resources");
        if (javaSrc.isDirectory()) {
            gametest.getJava().srcDir(javaSrc);
        }
        if (resourcesSrc.isDirectory()) {
            gametest.getResources().srcDir(resourcesSrc);
        }
    }

    private void configureTestTask(
            Project project,
            String taskName,
            String mode,
            String description,
            File reportDir,
            Provider<File> scanResultFile,
            String scanField,
            String username,
            int timeoutSeconds,
            boolean active,
            SourceSet gametestSourceSet,
            TaskProvider<Task> processAnnotations) {
        TaskProvider<JavaExec> taskProvider;
        try {
            taskProvider = project.getTasks().named(taskName, JavaExec.class);
        } catch (UnknownTaskException ex) {
            // RunConfigConfigurator didn't register the run tasks (umbrella /
            // disabled / loader-neutral mode). Nothing to configure.
            return;
        }

        taskProvider.configure(task -> {
            task.setGroup(AllayTaskGroups.TEST);
            task.setDescription(description);
            if (!active) {
                task.setEnabled(false);
                return;
            }
            // Add the gametest classes + their gametest-scope deps (trove-gametest
            // and friends) onto the launch classpath. RunConfigConfigurator only
            // put the MAIN source set + libBundle there; the test classes live in
            // the gametest source set and are loaded by FQN at runtime. The
            // FileCollection deduplicates against the libBundle/main entries the
            // run task already added.
            if (gametestSourceSet != null) {
                task.classpath(gametestSourceSet.getOutput());
                task.classpath(gametestSourceSet.getRuntimeClasspath());
                task.dependsOn(gametestSourceSet.getClassesTaskName());
            }
            task.getJvmArgumentProviders().add(new GameTestJvmArgs(
                    scanResultFile, scanField, mode, reportDir.getAbsolutePath(),
                    username, timeoutSeconds));
            if (processAnnotations != null) {
                task.dependsOn(processAnnotations);
            }
            task.doFirst("createTestReportDir", t -> {
                if (!reportDir.exists() && !reportDir.mkdirs()) {
                    throw new RuntimeException("Could not create test-report dir: " + reportDir);
                }
            });
        });
    }

    /**
     * Emits the {@code -Dtrove.gametest.*} JVM system properties that
     * trove-gametest reads at startup. The test-class FQNs come from the
     * {@code processAnnotations} scan JSON ({@code clientGameTests} /
     * {@code serverGameTests}), read at task-execution time so the list always
     * reflects the latest compile. An empty list still launches (trove-gametest
     * treats zero tests as a trivially-passing run).
     */
    static final class GameTestJvmArgs implements CommandLineArgumentProvider, Serializable {
        private final Provider<File> scanResultFile;
        private final String scanField;
        private final String mode;
        private final String reportDir;
        private final String username;
        private final int timeoutSeconds;

        GameTestJvmArgs(Provider<File> scanResultFile, String scanField, String mode,
                        String reportDir, String username, int timeoutSeconds) {
            this.scanResultFile = scanResultFile;
            this.scanField = scanField;
            this.mode = mode;
            this.reportDir = reportDir;
            this.username = username;
            this.timeoutSeconds = timeoutSeconds;
        }

        @Override
        public Iterable<String> asArguments() {
            List<String> tests = readTests(scanResultFile.get(), scanField);
            return List.of(
                    "-Dtrove.gametest.run=true",
                    "-Dtrove.gametest.mode=" + mode,
                    "-Dtrove.gametest.tests=" + String.join(",", tests),
                    "-Dtrove.gametest.report=" + reportDir,
                    "-Dtrove.gametest.username=" + username,
                    "-Dtrove.gametest.timeout=" + timeoutSeconds,
                    "-Dtrove.gametest.exitWhenDone=true");
        }

        private static List<String> readTests(File scanJson, String field) {
            List<String> tests = new ArrayList<>();
            if (scanJson == null || !scanJson.isFile()) {
                return tests;
            }
            try {
                JsonElement root = JsonParser.parseString(Files.readString(scanJson.toPath()));
                if (!root.isJsonObject()) {
                    return tests;
                }
                JsonObject obj = root.getAsJsonObject();
                JsonElement arr = obj.get(field);
                if (arr == null || !arr.isJsonArray()) {
                    return tests;
                }
                for (JsonElement el : (JsonArray) arr) {
                    tests.add(el.getAsString());
                }
            } catch (IOException e) {
                throw new RuntimeException(
                        "Could not read annotation scan output for game tests from " + scanJson, e);
            }
            return tests;
        }
    }
}
