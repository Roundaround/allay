package me.roundaround.allay.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.annotations.ScanGameTestsTask;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.BundledLibraryArtifact;
import me.roundaround.allay.dsl.GameTestExtension;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.UnknownTaskException;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.file.DuplicatesStrategy;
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
import java.util.Collection;
import java.util.List;
import java.util.Set;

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
    static final String SCAN_GAME_TESTS_TASK = "scanGameTests";

    /** Source set holding the consumer's {@code @ClientGameTest}/{@code @ServerGameTest} classes. */
    static final String GAMETEST_SOURCE_SET = "gametest";

    /** Where {@link ScanGameTestsTask} writes the discovered FQN lists. */
    private static final String SCAN_OUTPUT_PATH = "allay/gametest/tests.json";

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public GameTestConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);
        GameTestExtension gametest = extension.getGametest();

        // The gametest source set + its configurations are created at apply
        // time (NOT afterEvaluate) so the consumer's `dependencies { … }` block
        // can declare `gametestImplementation("…:trove-{loader}-gametest")`.
        // createSourceSet defaults true; when a consumer sets it false the source
        // set stays present but inert. The test framework is a gametest-scope
        // dep, NEVER libBundle, so it is never shaded into the SHIPPED mod jar —
        // under AL-051 it is instead shaded into a SEPARATE, test-only jar
        // (gametestShadowJar) that is relocated + staged only for the test runs.
        SourceSet gametestSourceSet = createGameTestSourceSet(project);

        // Dedicated game-test scan — kept OFF the main processAnnotations
        // pipeline to avoid a configuration cycle (processAnnotations →
        // populateModResources → main classes → compileGametestJava →
        // processAnnotations) and any manifest leakage from test sources.
        Provider<File> scanResultFile = project.getLayout().getBuildDirectory()
                .file(SCAN_OUTPUT_PATH)
                .map(rf -> rf.getAsFile());
        TaskProvider<ScanGameTestsTask> scanGameTests = project.getTasks().register(
                SCAN_GAME_TESTS_TASK, ScanGameTestsTask.class, task -> {
                    task.setGroup(AllayTaskGroups.TEST);
                    task.setDescription("Scans the gametest source set for @ClientGameTest / @ServerGameTest classes.");
                    task.getGameTestClasses().from(gametestSourceSet.getOutput().getClassesDirs());
                    task.getOutputFile().set(project.getLayout().getBuildDirectory().file(SCAN_OUTPUT_PATH));
                    task.dependsOn(gametestSourceSet.getClassesTaskName());
                });

        // AL-051: the relocated, test-only mod jar. Built from the gametest
        // library (trove-{loader}-gametest) + the consumer's gametest test
        // classes, relocated into the consumer's bundled-library namespace so
        // its references resolve against the consumer's relocated trove-core at
        // runtime. configureTestTask stages it into run/mods/ for the test runs.
        TaskProvider<ShadowJar> gametestShadowJar =
                registerGameTestShadowJar(project, gametestSourceSet);

        File reportRoot = new File(new File(project.getProjectDir(), "run"), "test-results");

        project.afterEvaluate(p -> {
            boolean enabled = gametest.getEnabled().get();
            boolean createSourceSet = gametest.getCreateSourceSet().get();
            String username = gametest.getUsername().get();
            int timeout = gametest.getTimeoutSeconds().get();

            // Fold a shared common/src/gametest/java tree into the gametest
            // source set (multi-loader consumers keep loader-neutral tests in
            // common/), mirroring CommonSourcesConfigurator for main.
            if (createSourceSet) {
                attachCommonGameTestSources(p, gametestSourceSet);
            }

            configureTestTask(p, RUN_CLIENT_TEST_TASK, "client",
                    "Launches the Minecraft client and runs every @ClientGameTest "
                            + "end-to-end (real window), then exits with a pass/fail status.",
                    new File(reportRoot, "clienttest"),
                    scanResultFile, "clientGameTests", username, timeout,
                    enabled && gametest.getEnableClientTests().get(),
                    createSourceSet ? gametestSourceSet : null,
                    scanGameTests, gametestShadowJar);

            configureTestTask(p, RUN_GAME_TEST_TASK, "server",
                    "Runs every @ServerGameTest headless via a GameTestServer, "
                            + "then exits with a pass/fail status.",
                    new File(reportRoot, "gametest"),
                    scanResultFile, "serverGameTests", username, timeout,
                    enabled && gametest.getEnableServerTests().get(),
                    createSourceSet ? gametestSourceSet : null,
                    scanGameTests, gametestShadowJar);
        });
    }

    /**
     * Register the {@code gametestShadowJar} task (AL-051): a Shadow jar that
     * bundles the game-test library (trove-{loader}-gametest) plus the
     * consumer's gametest test classes, relocated into the consumer's
     * bundled-library namespace ({@code <groupId>.<modId>.<libShortName>}) so it
     * matches the consumer's shipped shadowJar. Staged into {@code run/mods/} by
     * {@link #configureTestTask} as its own discoverable {@code trovegametest}
     * mod, it self-starts (no reflection) and its references to trove-core /
     * trove-common resolve against the consumer's relocated main jar.
     *
     * <p>The shade source is a narrow internal configuration — the consumer's
     * <em>directly</em>-declared gametest deps (the trove-{loader}-gametest jar +
     * the trove BOM platform), NOT the deps inherited from {@code implementation}
     * — so trove-common / libBundle are never re-bundled here. A second relocated
     * copy of trove-common would get its own {@code ClientLifecycle} class with
     * separate static dispatch state, and the runner's {@code onStart}
     * subscription would never reach the consumer's dispatch. (trove-common is a
     * {@code compileOnly} dep of trove-{loader}-gametest precisely so it stays
     * out of this resolution.)
     */
    private TaskProvider<ShadowJar> registerGameTestShadowJar(
            Project project, SourceSet gametestSourceSet) {
        Configuration gametestImpl = project.getConfigurations().getByName(
                gametestSourceSet.getImplementationConfigurationName());
        Configuration gametestShade = project.getConfigurations().create("gametestShade", c -> {
            c.setCanBeResolved(true);
            c.setCanBeConsumed(false);
            c.setTransitive(true);
            c.setDescription("Internal (AL-051): the relocatable game-test library "
                    + "(trove-{loader}-gametest) shaded into gametestShadowJar. The consumer's "
                    + "directly-declared gametest deps only — no inherited implementation / "
                    + "libBundle deps, so trove-common is never re-bundled.");
        });
        project.afterEvaluate(p ->
                gametestShade.getDependencies().addAll(gametestImpl.getDependencies()));

        return project.getTasks().register("gametestShadowJar", ShadowJar.class, task -> {
            String groupId = properties.groupId.get();
            String modId = properties.modId.get();
            String modManifestPath = activeLoader.modManifestPath();

            // The relocation namespace is keyed off the consumer's libBundle
            // identities (the same trove identity the shipped shadowJar uses).
            // Look libBundle up HERE, inside the lazy task-configure action:
            // LibraryBundleConfigurator runs AFTER GameTestConfigurator in the
            // apply chain, so the configuration does not yet exist at
            // registerGameTestShadowJar() time — only by task realization. Capture
            // the resolved-artifacts Provider (CC-safe), never the Configuration.
            Configuration libBundle = project.getConfigurations().findByName(
                    LibraryIdentity.BUNDLE_CONFIGURATION_NAME);
            Provider<Set<BundledLibraryArtifact>> libArtifacts = libBundle != null
                    ? libBundle.getIncoming().getArtifacts().getResolvedArtifacts()
                            .map(LibraryBundleConfigurator::toBundledArtifacts)
                    : project.provider(java.util.Set::of);

            task.setGroup(AllayTaskGroups.TEST);
            task.setDescription("Builds the relocated, test-only game-test mod jar (AL-051): "
                    + "trove-gametest + the gametest source set, relocated into the consumer's "
                    + "bundled-library namespace.");
            // Shade ONLY the narrow gametest config + the consumer's gametest
            // output. Setting the configuration list (rather than the Shadow
            // default of runtimeClasspath) also keeps the launch-classpath
            // FileCollection off the inputs, avoiding the "querying mapped value
            // before parseLaunchProfile completed" config-time read.
            task.getConfigurations().set(List.of(gametestShade));
            task.from(gametestSourceSet.getOutput());
            task.dependsOn(gametestSourceSet.getClassesTaskName());
            task.getArchiveClassifier().set("gametest");
            task.setDuplicatesStrategy(DuplicatesStrategy.EXCLUDE);
            task.mergeServiceFiles();

            // doFirst — add one relocate(libPkg -> consumerNamespace.libId) per
            // bundled-library identity, IDENTICAL to the consumer's shipped
            // shadowJar (reused via LibraryBundleConfigurator.relocatedPrefix), so
            // the test jar's trove references land on the same relocated classes.
            task.doFirst("relocateGameTestLibraries", action -> {
                Collection<LibraryIdentity> identities =
                        LibraryBundleConfigurator.uniqueIdentities(libArtifacts.get());
                for (LibraryIdentity identity : identities) {
                    task.relocate(identity.packagePrefix(),
                            LibraryBundleConfigurator.relocatedPrefix(groupId, modId, identity));
                }
            });
            // doLast — Shadow only relocates bytecode; rewrite the loader manifest
            // (the entrypoint FQN on Fabric) the same way the consumer jar does.
            task.doLast("rewriteGameTestResources", action -> {
                Collection<LibraryIdentity> identities =
                        LibraryBundleConfigurator.uniqueIdentities(libArtifacts.get());
                LibraryBundleConfigurator.rewriteLibraryResources(
                        task.getArchiveFile().get().getAsFile(),
                        modManifestPath, groupId, modId, identities);
            });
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
            TaskProvider<ScanGameTestsTask> scanGameTests,
            TaskProvider<ShadowJar> gametestShadowJar) {
        TaskProvider<JavaExec> taskProvider;
        try {
            taskProvider = project.getTasks().named(taskName, JavaExec.class);
        } catch (UnknownTaskException ex) {
            // RunConfigConfigurator didn't register the run tasks (umbrella /
            // disabled / loader-neutral mode). Nothing to configure.
            return;
        }

        // AL-051: stage the relocated gametest mod jar into the SAME run/mods/
        // the consumer's main shadowJar is staged into (by RunConfigConfigurator).
        // Capture only the archive Provider<File> (resolved at task time), never
        // the Task, for config-cache safety.
        File modsDir = new File(new File(project.getProjectDir(), "run"), "mods");
        Provider<File> gametestArchive = gametestShadowJar
                .flatMap(ShadowJar::getArchiveFile)
                .map(rf -> rf.getAsFile());

        taskProvider.configure(task -> {
            task.setGroup(AllayTaskGroups.TEST);
            task.setDescription(description);
            if (!active) {
                task.setEnabled(false);
                return;
            }
            // The gametest classes + the trove-gametest runner reach the run as a
            // SEPARATE, relocated mod jar (gametestShadowJar) staged into run/mods/
            // — NOT loose on the JVM classpath. Under Option B the consumer + its
            // bundled Trove run relocated, so a loose unrelocated gametest jar
            // would no longer resolve against them; the relocated test jar shares
            // the consumer's namespace and is discovered as its own
            // `trovegametest` mod that self-starts. (It stays inert on a plain
            // runClient: GameTestLauncher.bootstrap() gates on -Dtrove.gametest.run,
            // which only the test tasks set.)
            if (gametestSourceSet != null) {
                task.dependsOn(gametestShadowJar);
                task.doFirst("stageGameTestModJar", t -> {
                    File built = gametestArchive.get();
                    File staged = new File(modsDir, built.getName());
                    if (!modsDir.exists() && !modsDir.mkdirs()) {
                        throw new RuntimeException("Could not create run/mods dir: " + modsDir);
                    }
                    try {
                        Files.copy(built.toPath(), staged.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException e) {
                        throw new RuntimeException("Could not stage gametest mod jar to " + staged, e);
                    }
                });
            }
            task.getJvmArgumentProviders().add(new GameTestJvmArgs(
                    scanResultFile, scanField, mode, reportDir.getAbsolutePath(),
                    username, timeoutSeconds));
            task.dependsOn(scanGameTests);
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
