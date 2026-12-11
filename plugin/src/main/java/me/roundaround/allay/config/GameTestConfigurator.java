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
import me.roundaround.allay.dsl.McpExtension;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.UnknownTaskException;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.file.DuplicatesStrategy;
import org.gradle.api.logging.Logger;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.VerificationException;
import org.gradle.api.tasks.bundling.AbstractArchiveTask;
import org.gradle.process.CommandLineArgumentProvider;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Wires the two game-test launch tasks {@code runClientGameTests} and
 * {@code runServerGameTests}. {@link RunConfigConfigurator} already registered both as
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
 *       with a pass/fail status code.</li>
 *   <li>Adds the {@code dependsOn(processAnnotations)} edge so the scan JSON
 *       exists before launch.</li>
 *   <li>For both tasks, sets {@code ignoreExitValue} and adds a {@code doLast}
 *       that parses the JUnit-XML the run wrote and logs an end-of-run overview
 *       (every test, its PASS/FAIL status + duration, a totals line), then fails
 *       the build itself on any failure — so the overview is the last thing the
 *       task prints rather than being pre-empted by JavaExec's default
 *       non-zero-exit handling. (The server runner used to always exit 0, so a
 *       red server test couldn't fail the build; it now halts with the real
 *       pass/fail code, read back here.)</li>
 *   <li>Makes every game-test task take the build-wide {@link GameTestLaunchLock}
 *       so a multi-loader build launches one game at a time.</li>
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

    static final String RUN_CLIENT_GAME_TESTS_TASK = "runClientGameTests";
    static final String RUN_SERVER_GAME_TESTS_TASK = "runServerGameTests";
    static final String RUN_INTEGRATION_TESTS_TASK = "runIntegrationTests";
    static final String STOP_INTEGRATION_SERVER_TASK = "stopIntegrationServer";
    static final String SCAN_GAME_TESTS_TASK = "scanGameTests";

    /** How long to wait for the background server to open its port before failing the run. */
    private static final int INTEGRATION_SERVER_READY_TIMEOUT_SECONDS = 180;

    /** Source set holding the consumer's {@code @ClientGameTest}/{@code @ServerGameTest} classes. */
    static final String GAMETEST_SOURCE_SET = "gametest";

    /** Where {@link ScanGameTestsTask} writes the discovered FQN lists. */
    private static final String SCAN_OUTPUT_PATH = "allay/gametest/tests.json";

    /**
     * Gradle property naming the ad-hoc test filter:
     * {@code -Pallay.gametest.tests=<comma-separated patterns>}. Each pattern
     * matches a discovered test by full FQN, simple class name, or a {@code *} /
     * {@code ?} glob against either. Present + non-blank → overrides the in-source
     * {@code @Only} / {@code @Disabled} markers (see {@link #selectTests}).
     */
    static final String TEST_FILTER_PROPERTY = "allay.gametest.tests";
    static final String UPDATE_GOLDENS_PROPERTY = "updateGoldens";
    /** {@code -Pallay.gametest.handsOff=false}: client test runs may take focus and the real mouse again. */
    static final String HANDS_OFF_PROPERTY = "allay.gametest.handsOff";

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
        // it is instead shaded into a SEPARATE, test-only jar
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

        // The relocated, test-only mod jar. Built from the gametest library
        // (trove-{loader}-gametest) + the consumer's gametest test classes,
        // relocated into the consumer's bundled-library namespace so its
        // references resolve against the consumer's relocated trove-core at
        // runtime. configureTestTask stages it into run/mods/ for the test runs.
        TaskProvider<ShadowJar> gametestShadowJar =
                registerGameTestShadowJar(project, gametestSourceSet);

        File reportRoot = new File(new File(project.getProjectDir(), "run"), "test-results");

        // Ad-hoc, no-source-edit test selection. `-Pallay.gametest.tests=<patterns>`
        // (comma-separated; each matches by full FQN, simple class name, or a
        // `*`/`?` glob against either) overrides the in-source @Only / @Disabled
        // markers entirely — see #selectTests. Read via gradleProperty so it is a
        // tracked, config-cache-fingerprinted build input (same convention as
        // `allay.loaderpatch.continueOnError`). Empty string when unset → no filter.
        String testFilter = project.getProviders()
                .gradleProperty(TEST_FILTER_PROPERTY)
                .getOrElse("");

        // `-PupdateGoldens`: rewrite golden screenshots from this run's captures
        // instead of comparing against them. Per-run, not per-build — same
        // gradleProperty convention as the test filter above.
        boolean updateGoldens = project.getProviders()
                .gradleProperty(UPDATE_GOLDENS_PROPERTY)
                .isPresent();

        project.afterEvaluate(p -> {
            // libraryMode() is a DSL call in the consumer's `allay { }` block,
            // evaluated AFTER this plugin-apply, so it can only be read here. A
            // libraryMode() project IS the gametest harness library (e.g.
            // trove-{loader}-gametest): it hosts no @GameTest classes and has no
            // consumer to supply the relocated trove-common its entrypoint binds
            // against at runtime. RunConfigConfigurator already declines to
            // register the runClientGameTests / runServerGameTests tasks in this
            // mode; disable + un-group the scan and shadow-jar tasks too (they
            // would only scan an empty source set / build an empty relocated jar)
            // and skip the run-task wiring entirely. The gametest pipeline is a
            // consumer concern.
            if (extension.isLibraryMode()) {
                scanGameTests.configure(t -> {
                    t.setEnabled(false);
                    t.setGroup(null);
                });
                gametestShadowJar.configure(t -> {
                    t.setEnabled(false);
                    t.setGroup(null);
                });
                // The gametest source set exists only so a CONSUMER can declare
                // gametestImplementation deps; a library has none. Un-group its
                // compile/resources/classes plumbing so it stops cluttering the
                // library project's `tasks` listing (it is created eagerly at
                // apply time, before libraryMode() is known, so it can only be
                // tidied here).
                for (String taskName : List.of(
                        gametestSourceSet.getCompileJavaTaskName(),
                        gametestSourceSet.getProcessResourcesTaskName(),
                        gametestSourceSet.getClassesTaskName())) {
                    p.getTasks().named(taskName).configure(t -> t.setGroup(null));
                }
                return;
            }

            boolean enabled = gametest.getEnabled().get();
            boolean createSourceSet = gametest.getCreateSourceSet().get();
            String username = gametest.getUsername().get();
            int timeout = gametest.getTimeoutSeconds().get();
            int globalTimeout = gametest.getGlobalTimeoutSeconds().get();

            // Fold a shared common/src/gametest/java tree into the gametest
            // source set (multi-loader consumers keep loader-neutral tests in
            // common/), mirroring CommonSourcesConfigurator for main.
            if (createSourceSet) {
                attachCommonGameTestSources(p, gametestSourceSet);
            }

            // Golden-screenshot args for the client-side runs (assertScreenshot
            // lives on ClientTestContext; the server runner never captures).
            ScreenshotJvmSettings screenshotSettings = resolveScreenshotSettings(
                    gametest.getScreenshots(),
                    createSourceSet ? gametestSourceSet : null,
                    updateGoldens);

            configureTestTask(p, RUN_CLIENT_GAME_TESTS_TASK, "client",
                    "Launches the Minecraft client and runs every @ClientGameTest "
                            + "end-to-end (real window), prints a pass/fail overview at "
                            + "the end, and fails the build if any test failed.",
                    new File(reportRoot, "clientGameTests"),
                    scanResultFile, "clientGameTests", username, timeout, globalTimeout, testFilter,
                    enabled && gametest.getEnableClientTests().get(),
                    createSourceSet ? gametestSourceSet : null,
                    scanGameTests, gametestShadowJar, /*summarize*/ true, screenshotSettings);

            configureTestTask(p, RUN_SERVER_GAME_TESTS_TASK, "server",
                    "Boots a headless dedicated server and runs every @ServerGameTest, "
                            + "prints a pass/fail overview at the end, and fails the build "
                            + "if any test failed.",
                    new File(reportRoot, "serverGameTests"),
                    scanResultFile, "serverGameTests", username, timeout, globalTimeout, testFilter,
                    enabled && gametest.getEnableServerTests().get(),
                    createSourceSet ? gametestSourceSet : null,
                    scanGameTests, gametestShadowJar, /*summarize*/ true, /*screenshots*/ null);

            // Two-process integration: client (this task) drives a background
            // dedicated server (reused runServer). Gated on the client toggle —
            // it is a client-driven run.
            registerStopIntegrationServerTask(p);
            configureIntegrationTask(p, reportRoot, scanResultFile, username, timeout, globalTimeout, testFilter,
                    enabled && gametest.getEnableClientTests().get(),
                    createSourceSet ? gametestSourceSet : null,
                    scanGameTests, gametestShadowJar, screenshotSettings);

            if (McpBridge.arms(p)) {
                armMcpBridge(p, gametest.getMcp(), scanResultFile, scanGameTests, gametestShadowJar,
                        screenshotSettings, gametest.getEnableClientTests().get());
            } else if (McpBridge.requested(p)) {
                p.getLogger().warn("[allay] -P{} ignored for {}: its game-test pipeline is off "
                                + "(gametest.enabled / gametest.createSourceSet), so there is no harness to stage.",
                        McpBridge.PROPERTY, p.getDisplayName());
            }
        });
    }

    /**
     * Register the {@code gametestShadowJar} task: a Shadow jar that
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
            c.setDescription("Internal: the relocatable game-test library "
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
            boolean forge = activeLoader == LoaderProfile.FORGE;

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

            task.setDescription("Builds the relocated, test-only game-test mod jar: "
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
            // EXCLUDE would drop every copy but the first before mergeServiceFiles sees them
            task.filesMatching("META-INF/services/**",
                    details -> details.setDuplicatesStrategy(DuplicatesStrategy.INCLUDE));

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
                if (forge) {
                    stampMixinConfigs(task.getArchiveFile().get().getAsFile());
                }
            });
        });
    }

    /**
     * Forge reads mixin configs only from {@code MANIFEST.MF}'s {@code MixinConfigs}, which Shadow's manifest
     * lacks, so list the jar's root {@code *.mixins.json} there.
     */
    static void stampMixinConfigs(File jarFile) {
        try (FileSystem fs = FileSystems.newFileSystem(
                URI.create("jar:" + jarFile.toURI()), Map.of())) {
            List<String> configs;
            try (Stream<Path> entries = Files.list(fs.getPath("/"))) {
                configs = entries.map(entry -> entry.getFileName().toString())
                        .filter(name -> name.endsWith(".mixins.json"))
                        .sorted()
                        .toList();
            }
            if (configs.isEmpty()) {
                return;
            }
            Path manifestPath = fs.getPath("/META-INF/MANIFEST.MF");
            Manifest manifest = new Manifest();
            if (Files.exists(manifestPath)) {
                try (InputStream in = Files.newInputStream(manifestPath)) {
                    manifest.read(in);
                }
            }
            Attributes main = manifest.getMainAttributes();
            main.putIfAbsent(Attributes.Name.MANIFEST_VERSION, "1.0");
            main.put(new Attributes.Name("MixinConfigs"), String.join(",", configs));
            Files.createDirectories(manifestPath.getParent());
            try (OutputStream out = Files.newOutputStream(manifestPath)) {
                manifest.write(out);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to stamp MixinConfigs into " + jarFile, e);
        }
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
    public static SourceSet createGameTestSourceSet(Project project) {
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

    /**
     * Resolve the {@code screenshots { … }} DSL into the CC-safe value object
     * {@link GameTestJvmArgs} carries, or null when the feature is off / there
     * is nowhere to look for goldens. Golden dirs are source-tree paths (update
     * mode writes back into them, so classpath resources can't work): the
     * explicit {@code goldensDir} override wins; otherwise
     * {@code <resources-srcDir>/goldens} for each gametest resources dir, in
     * srcDir order — the loader project's own dir first, then the attached
     * common tree (see {@link #attachCommonGameTestSources}).
     */
    private ScreenshotJvmSettings resolveScreenshotSettings(
            me.roundaround.allay.dsl.ScreenshotsExtension screenshots,
            SourceSet gametestSourceSet,
            boolean updateGoldens) {
        if (!screenshots.getEnabled().get()) {
            return null;
        }
        List<String> goldenDirs = new ArrayList<>();
        if (screenshots.getGoldensDir().isPresent()) {
            goldenDirs.add(screenshots.getGoldensDir().get().getAsFile().getAbsolutePath());
        } else if (gametestSourceSet != null) {
            for (File srcDir : gametestSourceSet.getResources().getSrcDirs()) {
                goldenDirs.add(new File(srcDir, "goldens").getAbsolutePath());
            }
        }
        if (goldenDirs.isEmpty()) {
            return null;
        }
        return new ScreenshotJvmSettings(
                String.join(",", goldenDirs),
                screenshots.getWindowWidth().get() + "x" + screenshots.getWindowHeight().get()
                        + "x" + screenshots.getGuiScale().get(),
                screenshots.getChannelTolerance().get(),
                screenshots.getMaxDiffPercent().get(),
                updateGoldens,
                activeLoader == null ? "" : activeLoader.id());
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
            int globalTimeoutSeconds,
            String filterSpec,
            boolean active,
            SourceSet gametestSourceSet,
            TaskProvider<ScanGameTestsTask> scanGameTests,
            TaskProvider<ShadowJar> gametestShadowJar,
            boolean summarize,
            ScreenshotJvmSettings screenshotSettings) {
        TaskProvider<JavaExec> taskProvider;
        try {
            taskProvider = project.getTasks().named(taskName, JavaExec.class);
        } catch (UnknownTaskException ex) {
            // RunConfigConfigurator didn't register the run tasks (umbrella /
            // disabled / loader-neutral mode). Nothing to configure.
            return;
        }

        File modsDir = modsDir(project);

        taskProvider.configure(task -> {
            task.setGroup(AllayTaskGroups.TEST);
            task.setDescription(description);
            if (!active) {
                task.setEnabled(false);
                return;
            }
            // A Fabric mod that restricts its fabric.mod.json `environment` is not
            // loaded by Fabric on the other side's launch — a dedicated server never
            // loads a client-only mod (nor a client a server-only one). The relocated
            // trove-gametest harness resolves its trove-common refs against that
            // (absent) consumer jar, so the run would crash (NoClassDefFoundError on
            // the consumer's relocated ServerLifecycle) instead of doing anything.
            // Skip cleanly: the no-op smoke still runs on NeoForge/Forge, which load
            // both sides — so this only gates the Fabric tasks.
            if (activeLoader == LoaderProfile.FABRIC && gametestSourceSet != null) {
                File consumerManifest = new File(project.getProjectDir(),
                        "src/main/resources/" + activeLoader.modManifestPath());
                task.onlyIf(
                        "consumer's " + activeLoader.modManifestPath() + " environment excludes the "
                                + mode + " side — a Fabric " + mode + " launch does not load the mod"
                                + " (its no-op smoke runs on NeoForge/Forge)",
                        t -> !fabricEnvironmentExcludesSide(consumerManifest, mode));
            }
            // Wall-clock backstop: kill the launched JVM (and fail the build) if the
            // run hasn't finished in time, so a wedged run never leaves a server
            // idling forever. For runIntegrationTests the stopIntegrationServer
            // finalizer additionally reaps the background server on this failure.
            // One game launch at a time, even for a root-level task under org.gradle.parallel.
            task.usesService(project.getGradle().getSharedServices().registerIfAbsent(
                    GameTestLaunchLock.NAME, GameTestLaunchLock.class,
                    spec -> spec.getMaxParallelUsages().set(1)));
            task.getTimeout().set(java.time.Duration.ofSeconds(globalTimeoutSeconds));
            // Both test tasks own their pass/fail reporting: don't let a non-zero
            // exit (a failed test — trove-gametest halts with 1) abort the task
            // before the doLast overview below runs. We re-fail the build ourselves
            // once the overview is logged.
            if (summarize) {
                task.setIgnoreExitValue(true);
            }
            // The gametest classes + the trove-gametest runner reach the run as a
            // SEPARATE, relocated mod jar (gametestShadowJar) staged into run/mods/
            // — NOT loose on the JVM classpath. Under Option B the consumer + its
            // bundled Trove run relocated, so a loose unrelocated gametest jar
            // would no longer resolve against them; the relocated test jar shares
            // the consumer's namespace and is discovered as its own
            // `trovegametest` mod that self-starts. (The plain run tasks
            // unstage it again — see RunConfigConfigurator — so it neither
            // loads nor shows in the mods list outside the test launches;
            // this doFirst re-stages it for every test run.)
            if (gametestSourceSet != null) {
                stageGameTestModJar(task, modsDir, gametestShadowJar);
            }
            if ("server".equals(mode)) {
                // Bind any free port, so server game tests in concurrent builds don't collide on 25565.
                task.args("--port", "0");
            } else if (project.getProviders().gradleProperty(HANDS_OFF_PROPERTY).map(v -> !"false".equals(v))
                    .getOrElse(true)) {
                // Open the window without focusing it; the environment also reaches NeoForge's early window.
                task.environment("SDL_WINDOW_ACTIVATE_WHEN_SHOWN", "0");
                task.environment("SDL_WINDOW_ACTIVATE_WHEN_RAISED", "0");
            } else {
                task.jvmArgs("-Dtrove.gametest.handsOff=false");
            }
            task.getJvmArgumentProviders().add(new GameTestJvmArgs(
                    scanResultFile, scanField, mode, reportDir.getAbsolutePath(),
                    username, timeoutSeconds, filterSpec, screenshotSettings));
            if (screenshotSettings != null) {
                // Keep the dependency graph honest: a changed golden is a changed
                // test expectation. fileTree tolerates dirs that don't exist yet.
                List<Object> goldenTrees = new ArrayList<>();
                for (String dir : screenshotSettings.goldenDirsList()) {
                    goldenTrees.add(project.fileTree(dir));
                }
                task.getInputs().files(goldenTrees).withPropertyName("screenshotGoldens");
            }
            task.dependsOn(scanGameTests);
            // Same reason as the run tasks: no eula.txt means no server boot.
            task.dependsOn("prepareDevWorld");
            task.doFirst("prepareTestReportDir", t -> {
                if (!reportDir.exists() && !reportDir.mkdirs()) {
                    throw new RuntimeException("Could not create test-report dir: " + reportDir);
                }
                // Clear last run's reports so a run that crashes BEFORE writing one
                // doesn't leave us summarizing (and passing/failing on) stale results.
                deleteReports(reportDir);
                deleteRecursively(new File(reportDir, "screenshots"));
            });
            // Surface what the @Only/@Disabled/-P filtering actually resolved to,
            // BEFORE the (slow) launch — so a typo'd -P pattern or a forgotten
            // @Only doesn't silently run the wrong set. doFirst runs before
            // JavaExec queries GameTestJvmArgs, and both read the same tests.json,
            // so the logged list matches what is launched.
            task.doFirst("logGameTestSelection", t -> logSelection(
                    t.getLogger(), taskName, scanResultFile.get(), scanField, filterSpec));

            // Fail fast: if the scan + @Only/@Disabled/-P filter resolve to zero
            // tests, abort BEFORE launching anything (registered last so it runs
            // first among the doFirsts) — otherwise the JVM boots with the
            // -Dtrove.gametest.* properties set but, with no tests (or no harness
            // wired at all), nothing arms and it just idles.
            task.doFirst("failIfNoTests", t -> failIfNoTests(
                    taskName, mode, scanResultFile.get(), scanField, filterSpec));

            // End-of-run overview (runClientGameTests only). Parses the JUnit-XML
            // trove-gametest just wrote, logs a per-test PASS/FAIL table + totals,
            // then re-derives the build's pass/fail from the report + the captured
            // exit code (see #setIgnoreExitValue above) — so the overview is the
            // last thing the task prints, even on failure.
            if (summarize) {
                task.doLast("logGameTestSummary", t -> {
                    var execResult = ((JavaExec) t).getExecutionResult().getOrNull();
                    int exitCode = execResult == null ? 0 : execResult.getExitValue();
                    List<TestOutcome> outcomes = readOutcomes(reportDir, t.getLogger());
                    logSummary(t.getLogger(), taskName, mode, outcomes);
                    // Screenshot artifacts + update banner before failBuildIfNeeded —
                    // it throws, and the artifact paths are the failure's story.
                    logScreenshotResults(t.getLogger(), reportDir);
                    failBuildIfNeeded(taskName, mode, outcomes, exitCode);
                });
            }
        });
    }

    private static File modsDir(Project project) {
        return new File(new File(project.getProjectDir(), "run"), "mods");
    }

    /**
     * Stage the relocated gametest jar into the run's {@code mods/} (the same dir
     * the consumer jar is staged into) before launch. Only the archive's CC-safe
     * components are captured, never the task; its {@code gametest} classifier
     * keeps the prior-version cleanup off the sibling consumer jar.
     */
    private static void stageGameTestModJar(JavaExec task, File modsDir,
                                            TaskProvider<ShadowJar> gametestShadowJar) {
        Provider<File> archive = gametestShadowJar.flatMap(ShadowJar::getArchiveFile).map(rf -> rf.getAsFile());
        Provider<String> version = gametestShadowJar.flatMap(ShadowJar::getArchiveVersion).orElse("");
        Provider<String> classifier = gametestShadowJar.flatMap(ShadowJar::getArchiveClassifier).orElse("");
        Provider<String> extension = gametestShadowJar.flatMap(ShadowJar::getArchiveExtension).orElse("jar");
        task.dependsOn(gametestShadowJar);
        task.doFirst("stageGameTestModJar", t -> RunModsStaging.stage(
                modsDir, archive.get(), version.get(), classifier.get(), extension.get(), t.getLogger()));
    }

    /**
     * {@code -Pallay.mcp}: {@code runClient} / {@code runClientAuthenticated} stage the
     * harness jar (RunConfigConfigurator skips their unstage) and get the
     * {@code -Dtrove.mcp.*} args; {@code runClientGameTests} gets the args on top of its
     * own. The plain runs take no {@link GameTestLaunchLock} — it would hold off game
     * tests for the whole session, and a port clash is the bridge's to log.
     */
    private static void armMcpBridge(Project project, McpExtension mcp, Provider<File> scanResultFile,
                                     TaskProvider<ScanGameTestsTask> scanGameTests,
                                     TaskProvider<ShadowJar> gametestShadowJar,
                                     ScreenshotJvmSettings screenshotSettings, boolean clientTestsActive) {
        int port = mcp.getPort().get();
        boolean allowRemoteServers = mcp.getAllowRemoteServers().get();
        String tokenFile = McpBridge.tokenFile(project.getGradle().getGradleUserHomeDir().toPath())
                .toAbsolutePath().toString();
        String endpoint = port == 0 ? "a free port (see the game log)" : "http://127.0.0.1:" + port + "/mcp";
        File modsDir = modsDir(project);
        Set<String> taskNames = project.getTasks().getNames();

        for (String taskName : McpBridge.ARMED_PLAIN_RUNS) {
            if (!taskNames.contains(taskName)) {
                continue;
            }
            boolean warnRemote = allowRemoteServers && McpBridge.AUTHENTICATED_RUN.equals(taskName);
            project.getTasks().named(taskName, JavaExec.class).configure(task -> {
                task.dependsOn(scanGameTests);
                stageGameTestModJar(task, modsDir, gametestShadowJar);
                task.getJvmArgumentProviders().add(new McpBridge.McpJvmArgs(scanResultFile,
                        mcpSettings(task, port, tokenFile, allowRemoteServers), screenshotSettings));
                task.doFirst("logMcpBridge", t -> t.getLogger().lifecycle(
                        "[allay] {}: MCP bridge armed on {} (token: {})", taskName, endpoint, tokenFile));
                if (warnRemote) {
                    task.doFirst("warnMcpRemoteServers", t -> t.getLogger().warn(
                            "[allay] {}: gametest.mcp.allowRemoteServers is on, so an agent connected to the "
                                    + "MCP bridge can join public servers as your real Microsoft account.",
                            taskName));
                }
            });
        }
        if (clientTestsActive && taskNames.contains(RUN_CLIENT_GAME_TESTS_TASK)) {
            project.getTasks().named(RUN_CLIENT_GAME_TESTS_TASK, JavaExec.class).configure(task ->
                    task.getJvmArgumentProviders().add(new McpBridge.McpJvmArgs(scanResultFile,
                            mcpSettings(task, port, tokenFile, allowRemoteServers), null)));
        }
    }

    private static McpBridge.McpJvmSettings mcpSettings(JavaExec task, int port, String tokenFile,
                                                        boolean allowRemoteServers) {
        return new McpBridge.McpJvmSettings(port,
                new File(task.getWorkingDir(), ".trove-mcp").getAbsolutePath(), tokenFile, allowRemoteServers);
    }

    // ----- runIntegrationTests: two-process (server + client) orchestration -----

    /**
     * Turn the plain {@code runIntegrationTests} CLIENT launch (registered by
     * {@code RunConfigConfigurator}) into the two-process orchestrator: it boots a
     * background dedicated server by reusing {@code runServer}'s resolved command,
     * waits for the server to open its port, runs the client in
     * {@code client-integration} mode (the integration {@code @ClientGameTest}s
     * connect to {@code localhost:<port>} via
     * {@code ClientTestContext.connectToRemoteServer}), and aggregates the client's
     * report into one verdict. The background server is always torn down by the
     * {@code stopIntegrationServer} finalizer.
     *
     * <p>Reuses {@link #configureTestTask} for the client wiring (mode, gametest-jar
     * staging, report dir, the {@code -Dtrove.gametest.*} props, the summary →
     * verdict {@code doLast}); this method adds the server orchestration on top.
     *
     * <p>Opts out of the configuration cache (the sanctioned
     * {@code notCompatibleWithConfigurationCache}) because it reads {@code runServer}'s
     * resolved command line at execution and manages a child process — neither fits
     * the CC model. Every other Allay run/test task stays CC-compatible.
     *
     * <p>Discovers its tests from the {@code @IntegrationGameTest} marker (a distinct
     * scan bucket from {@code @ClientGameTest}, so an integration test never runs in
     * the single-process client pass and vice-versa). Narrow with
     * {@code -Pallay.gametest.tests}.
     *
     * <p><b>The live two-process run is parked as future work.</b> Beyond needing an
     * OpenGL display (like every {@code @ClientGameTest}), the throwaway server must be
     * joinable by the test client, and making an <em>unauthenticated</em> client
     * connect proved to be too many hoops: the server needs offline-mode +
     * {@code ops.json} priming, and the background-server spawn trips Gradle's
     * execution-time instrumentation of {@code ProcessBuilder.start()}
     * ({@code Instrumented.start} NPEs on a null inputs listener). The likely better
     * direction is to require <em>fully authenticated</em> test-client credentials
     * instead of bending the server to accept an offline client — revisit then. Until
     * then this task is wired but not expected to go green; it is not part of
     * {@code check}.
     */
    private void configureIntegrationTask(
            Project project, File reportRoot, Provider<File> scanResultFile,
            String username, int timeoutSeconds, int globalTimeoutSeconds, String filterSpec, boolean active,
            SourceSet gametestSourceSet, TaskProvider<ScanGameTestsTask> scanGameTests,
            TaskProvider<ShadowJar> gametestShadowJar, ScreenshotJvmSettings screenshotSettings) {
        TaskProvider<JavaExec> taskProvider;
        try {
            taskProvider = project.getTasks().named(RUN_INTEGRATION_TESTS_TASK, JavaExec.class);
        } catch (UnknownTaskException ex) {
            return;
        }
        File reportDir = new File(reportRoot, "integrationTests");

        configureTestTask(project, RUN_INTEGRATION_TESTS_TASK, "client-integration",
                "EXPERIMENTAL — boots a background dedicated server (runServer) and runs every "
                        + "@IntegrationGameTest against it (real client → remote server), then aggregates a "
                        + "pass/fail verdict. The two-process launch is config-verified but has not been "
                        + "run end-to-end. Select integration tests with -Pallay.gametest.tests.",
                reportDir, scanResultFile, "integrationGameTests", username, timeoutSeconds, globalTimeoutSeconds,
                filterSpec, active, gametestSourceSet, scanGameTests, gametestShadowJar, /*summarize*/ true,
                screenshotSettings);

        if (!active) {
            return;
        }

        // The consumer-mod + gametest jars, staged into the shared run/mods so the
        // background server (which shares run/) sees the mod. Same archive selection
        // runClient / runServer use.
        boolean bundling = project.getTasks().findByName("shadowJar") != null;
        TaskProvider<? extends AbstractArchiveTask> modArchiveTask = bundling
                ? project.getTasks().named("shadowJar", ShadowJar.class)
                : project.getTasks().named("jar", org.gradle.api.tasks.bundling.Jar.class);
        Provider<File> modArchive = modArchiveTask.flatMap(AbstractArchiveTask::getArchiveFile).map(rf -> rf.getAsFile());
        Provider<String> modVersion = modArchiveTask.flatMap(AbstractArchiveTask::getArchiveVersion).orElse("");
        Provider<String> modClassifier = modArchiveTask.flatMap(AbstractArchiveTask::getArchiveClassifier).orElse("");
        Provider<String> modExtension = modArchiveTask.flatMap(AbstractArchiveTask::getArchiveExtension).orElse("jar");

        Provider<File> gametestArchive = gametestShadowJar.flatMap(ShadowJar::getArchiveFile).map(rf -> rf.getAsFile());
        Provider<String> gametestVersion = gametestShadowJar.flatMap(ShadowJar::getArchiveVersion).orElse("");
        Provider<String> gametestClassifier = gametestShadowJar.flatMap(ShadowJar::getArchiveClassifier).orElse("");
        Provider<String> gametestExtension = gametestShadowJar.flatMap(ShadowJar::getArchiveExtension).orElse("jar");

        File runDir = new File(project.getProjectDir(), "run");
        File modsDir = new File(runDir, "mods");
        File integrationDir = new File(runDir, "integration");
        File pidFile = new File(integrationDir, "server.pid");
        File serverLog = new File(integrationDir, "server.log");
        AtomicInteger serverPort = new AtomicInteger();

        taskProvider.configure(task -> {
            task.notCompatibleWithConfigurationCache(
                    "runIntegrationTests reads runServer's resolved command line at execution and "
                            + "manages a background dedicated-server process");
            task.dependsOn("prepareDevWorld", modArchiveTask, gametestShadowJar, scanGameTests);
            task.finalizedBy(STOP_INTEGRATION_SERVER_TASK);
            // Where the client connects (client-integration mode reads this).
            task.getJvmArgumentProviders().add((CommandLineArgumentProvider) () ->
                    List.of("-Dtrove.gametest.serverAddress=localhost:" + serverPort.get()));
            // Stage the mod + gametest jar, launch the server, wait for its port.
            // Re-stages idempotently so it never races the per-task staging doFirsts
            // (doFirst order is unspecified across configurators).
            task.doFirst("launchIntegrationServer", t -> {
                // Fail before launching the server if no integration tests resolve.
                failIfNoTests(RUN_INTEGRATION_TESTS_TASK, "client-integration",
                        scanResultFile.get(), "integrationGameTests", filterSpec);
                RunModsStaging.stage(modsDir, modArchive.get(), modVersion.get(),
                        modClassifier.get(), modExtension.get(), t.getLogger());
                RunModsStaging.stage(modsDir, gametestArchive.get(), gametestVersion.get(),
                        gametestClassifier.get(), gametestExtension.get(), t.getLogger());
                if (!integrationDir.exists() && !integrationDir.mkdirs()) {
                    throw new RuntimeException("could not create " + integrationDir);
                }
                JavaExec runServer = (JavaExec) t.getProject().getTasks().getByName("runServer");
                // A free port, not server.properties' 25565, so concurrent builds don't collide.
                int port = freePort();
                serverPort.set(port);
                String serverAddress = "localhost:" + port;
                List<String> command = new ArrayList<>(runServer.getCommandLine());
                command.add("--port");
                command.add(Integer.toString(port));
                ProcessBuilder builder = new ProcessBuilder(command)
                        .directory(runServer.getWorkingDir())
                        .redirectErrorStream(true)
                        .redirectOutput(serverLog);
                Process server;
                try {
                    server = builder.start();
                    Files.writeString(pidFile.toPath(), Long.toString(server.pid()));
                } catch (IOException e) {
                    throw new RuntimeException("could not launch the integration server", e);
                }
                t.getLogger().lifecycle("[allay] integration server starting (pid {}); waiting for {} (log: {})",
                        server.pid(), serverAddress, serverLog);
                if (!waitForServerPort(server, port,
                        INTEGRATION_SERVER_READY_TIMEOUT_SECONDS)) {
                    killProcessTree(server);
                    throw new VerificationException(RUN_INTEGRATION_TESTS_TASK
                            + ": the dedicated server did not open " + serverAddress + " within "
                            + INTEGRATION_SERVER_READY_TIMEOUT_SECONDS + "s (see " + serverLog + ")");
                }
                t.getLogger().lifecycle("[allay] integration server ready at {}", serverAddress);
            });
        });
    }

    /**
     * Registers the {@code stopIntegrationServer} finalizer: it kills the
     * background dedicated server {@code runIntegrationTests} started, reading its
     * PID from {@code run/integration/server.pid}. Always runs (a finalizer fires
     * even when the finalized task fails), so the server never lingers. A no-op
     * when there is no pid file. CC-safe (captures only the pid file path).
     */
    private void registerStopIntegrationServerTask(Project project) {
        if (project.getTasks().findByName(STOP_INTEGRATION_SERVER_TASK) != null) {
            return;
        }
        File pidFile = new File(new File(new File(project.getProjectDir(), "run"), "integration"), "server.pid");
        project.getTasks().register(STOP_INTEGRATION_SERVER_TASK, task -> {
            task.setDescription("Stops the background dedicated server started by runIntegrationTests.");
            task.doLast(t -> stopServerByPidFile(pidFile, t.getLogger()));
        });
    }

    /**
     * Poll the server's TCP port until it accepts a connection, the server process
     * dies, or the timeout elapses. Returns {@code true} once the port is open.
     */
    private static int freePort() {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new RuntimeException("could not find a free port for the integration server", e);
        }
    }

    private static boolean waitForServerPort(Process server, int port, int timeoutSeconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            if (!server.isAlive()) {
                return false;
            }
            try (java.net.Socket socket = new java.net.Socket()) {
                socket.connect(new java.net.InetSocketAddress("localhost", port), 1000);
                return true;
            } catch (IOException notYet) {
                // not listening yet — keep polling
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** Stop a process and its descendants, escalating to forcible after a grace period. */
    private static void killProcessTree(Process process) {
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    /** Finalizer body: kill the server named in {@code pidFile} (+ its descendants), then delete the file. */
    private static void stopServerByPidFile(File pidFile, Logger log) {
        if (!pidFile.isFile()) {
            return;
        }
        try {
            long pid = Long.parseLong(Files.readString(pidFile.toPath()).trim());
            ProcessHandle.of(pid).ifPresent(handle -> {
                handle.descendants().forEach(ProcessHandle::destroy);
                handle.destroy();
            });
        } catch (IOException | NumberFormatException e) {
            log.warn("[allay] could not stop the integration server from {}: {}", pidFile, e.toString());
        } finally {
            pidFile.delete();
        }
    }

    /**
     * Decide the build's pass/fail from the parsed {@link TestOutcome}s + the
     * run's captured exit code, throwing a {@link VerificationException} (with
     * a one-line reason) when the run wasn't clean. Three distinct shapes:
     * <ol>
     *   <li>No report at all → the run launched (fail-fast already confirmed tests
     *       were selected) but produced no results: the server/client failed to
     *       boot, the harness mod wasn't present, or it crashed before writing one.
     *       Always a failure — an empty report is never a pass, since a launched
     *       run is expected to produce results.</li>
     *   <li>One or more failed tests → the normal red-test case.</li>
     *   <li>All tests green but a non-zero exit → a post-test / shutdown failure
     *       the report doesn't capture.</li>
     * </ol>
     */
    static void failBuildIfNeeded(String taskName, String mode, List<TestOutcome> outcomes, int exitCode) {
        if (outcomes.isEmpty()) {
            throw new VerificationException(taskName + ": the run produced no test results"
                    + (exitCode != 0 ? " (exit code " + exitCode + ")" : "")
                    + " — the " + mode + " failed to start or the harness never ran (see the log above).");
        }
        long failed = outcomes.stream().filter(o -> !o.passed()).count();
        if (failed > 0) {
            throw new VerificationException(taskName + ": " + failed + " of " + outcomes.size()
                    + " " + mode + " game test" + (outcomes.size() == 1 ? "" : "s") + " failed (see overview above).");
        }
        if (exitCode != 0) {
            throw new VerificationException(taskName + ": all " + outcomes.size()
                    + " " + mode + " game tests passed, but the " + mode + " exited with code " + exitCode
                    + " (a post-test/shutdown failure) — see the log above.");
        }
    }

    /**
     * Emits the {@code -Dtrove.gametest.*} JVM system properties that
     * trove-gametest reads at startup. The candidate test-class FQNs come from
     * the gametest scan JSON ({@code clientGameTests} / {@code serverGameTests}),
     * read at task-execution time so the list always reflects the latest compile,
     * then narrowed by {@link #selectTests} — the in-source {@code @Only} /
     * {@code @Disabled} markers, or an explicit {@code -Pallay.gametest.tests}
     * override. An empty resolved list still launches (trove-gametest treats zero
     * tests as a trivially-passing run).
     */
    static final class GameTestJvmArgs implements CommandLineArgumentProvider, Serializable {
        private final Provider<File> scanResultFile;
        private final String scanField;
        private final String mode;
        private final String reportDir;
        private final String username;
        private final int timeoutSeconds;
        private final String filterSpec;
        private final ScreenshotJvmSettings screenshotSettings;

        GameTestJvmArgs(Provider<File> scanResultFile, String scanField, String mode,
                        String reportDir, String username, int timeoutSeconds, String filterSpec,
                        ScreenshotJvmSettings screenshotSettings) {
            this.scanResultFile = scanResultFile;
            this.scanField = scanField;
            this.mode = mode;
            this.reportDir = reportDir;
            this.username = username;
            this.timeoutSeconds = timeoutSeconds;
            this.filterSpec = filterSpec;
            this.screenshotSettings = screenshotSettings;
        }

        @Override
        public Iterable<String> asArguments() {
            File scanJson = scanResultFile.get();
            List<String> tests = selectTests(
                    readField(scanJson, scanField),
                    readField(scanJson, "onlyGameTests"),
                    readField(scanJson, "disabledGameTests"),
                    filterSpec);
            List<String> args = new ArrayList<>(List.of(
                    "-Dtrove.gametest.run=true",
                    "-Dtrove.gametest.mode=" + mode,
                    "-Dtrove.gametest.tests=" + String.join(",", tests),
                    "-Dtrove.gametest.report=" + reportDir,
                    "-Dtrove.gametest.username=" + username,
                    "-Dtrove.gametest.timeout=" + timeoutSeconds,
                    "-Dtrove.gametest.exitWhenDone=true"));
            if (screenshotSettings != null) {
                args.addAll(screenshotSettings.jvmArgs());
                if (screenshotSettings.updateGoldens()) {
                    args.add("-Dtrove.gametest.updateGoldens=true");
                }
            }
            if ("server".equals(mode)) {
                // Let trove-gametest's ClientClassProbe call ClassLoader#findLoadedClass
                // reflectively — the strong "was a client class actually loaded" path.
                args.add("--add-opens=java.base/java.lang=ALL-UNNAMED");
            }
            return args;
        }
    }

    /**
     * CC-safe carrier for the resolved {@code screenshots { … }} DSL values that
     * {@link GameTestJvmArgs} turns into {@code -Dtrove.gametest.*} properties.
     * {@code goldenDirs} is the CSV the runtime consumes verbatim. Plain
     * serializable class, not a record — Gradle's configuration-cache bean
     * codec fails to reconstruct records nested in argument providers.
     */
    static final class ScreenshotJvmSettings implements Serializable {
        private final String goldenDirs;
        private final String windowSpec;
        private final int channelTolerance;
        private final double maxDiffPercent;
        private final boolean updateGoldens;
        private final String loaderId;

        ScreenshotJvmSettings(String goldenDirs, String windowSpec, int channelTolerance,
                              double maxDiffPercent, boolean updateGoldens, String loaderId) {
            this.goldenDirs = goldenDirs;
            this.windowSpec = windowSpec;
            this.channelTolerance = channelTolerance;
            this.maxDiffPercent = maxDiffPercent;
            this.updateGoldens = updateGoldens;
            this.loaderId = loaderId;
        }

        String goldenDirs() {
            return goldenDirs;
        }

        String windowSpec() {
            return windowSpec;
        }

        int channelTolerance() {
            return channelTolerance;
        }

        double maxDiffPercent() {
            return maxDiffPercent;
        }

        boolean updateGoldens() {
            return updateGoldens;
        }

        String loaderId() {
            return loaderId;
        }

        List<String> goldenDirsList() {
            return List.of(goldenDirs.split(","));
        }

        /** The comparison settings as {@code -Dtrove.gametest.*} args; {@code updateGoldens} is the caller's. */
        List<String> jvmArgs() {
            return List.of(
                    "-Dtrove.gametest.goldenDirs=" + goldenDirs,
                    "-Dtrove.gametest.loader=" + loaderId,
                    "-Dtrove.gametest.screenshot.window=" + windowSpec,
                    "-Dtrove.gametest.screenshot.channelTolerance=" + channelTolerance,
                    "-Dtrove.gametest.screenshot.maxDiffPercent=" + maxDiffPercent);
        }
    }

    /**
     * Resolve the ordered FQN run-list for one side from the scan lists.
     * Precedence:
     * <ol>
     *   <li>An explicit {@code -Pallay.gametest.tests} {@code filterSpec} wins:
     *       keep every {@code all} FQN matching any pattern (by full FQN, simple
     *       class name, or {@code *}/{@code ?} glob against either). It
     *       deliberately ignores {@code @Only} / {@code @Disabled} so you can
     *       force-run even a disabled test by naming it.</li>
     *   <li>Otherwise drop every {@code @Disabled} class; then, if any
     *       {@code @Only} class is present ON THIS SIDE, restrict to those.
     *       ({@code @Disabled} wins over {@code @Only} on the same class, since
     *       the drop happens first.)</li>
     * </ol>
     * The result preserves {@code all}'s scan order. {@code only} / {@code disabled}
     * are side-agnostic; only their intersection with {@code all} affects this side.
     */
    static List<String> selectTests(List<String> all, List<String> only,
                                    List<String> disabled, String filterSpec) {
        if (filterSpec != null && !filterSpec.isBlank()) {
            List<String> patterns = parsePatterns(filterSpec);
            List<String> selected = new ArrayList<>();
            for (String fqn : all) {
                if (matchesAny(fqn, patterns)) {
                    selected.add(fqn);
                }
            }
            return selected;
        }
        Set<String> disabledSet = new HashSet<>(disabled);
        Set<String> onlySet = new HashSet<>(only);
        boolean focusActive = all.stream().anyMatch(onlySet::contains);
        List<String> selected = new ArrayList<>();
        for (String fqn : all) {
            if (disabledSet.contains(fqn)) {
                continue;
            }
            if (focusActive && !onlySet.contains(fqn)) {
                continue;
            }
            selected.add(fqn);
        }
        return selected;
    }

    /** Split a {@code -Pallay.gametest.tests} value into trimmed, non-empty patterns. */
    static List<String> parsePatterns(String filterSpec) {
        List<String> patterns = new ArrayList<>();
        for (String raw : filterSpec.split(",")) {
            String pattern = raw.trim();
            if (!pattern.isEmpty()) {
                patterns.add(pattern);
            }
        }
        return patterns;
    }

    private static boolean matchesAny(String fqn, List<String> patterns) {
        for (String pattern : patterns) {
            if (matches(fqn, pattern)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A pattern matches a test FQN if it equals — or, when it contains a
     * {@code *} / {@code ?} glob, matches — either the full FQN or its simple
     * class name. Case-sensitive.
     */
    static boolean matches(String fqn, String pattern) {
        String simple = simpleName(fqn);
        if (pattern.indexOf('*') < 0 && pattern.indexOf('?') < 0) {
            return pattern.equals(fqn) || pattern.equals(simple);
        }
        Pattern regex = globToPattern(pattern);
        return regex.matcher(fqn).matches() || regex.matcher(simple).matches();
    }

    private static Pattern globToPattern(String glob) {
        StringBuilder sb = new StringBuilder(glob.length() + 8);
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            switch (c) {
                case '*' -> sb.append(".*");
                case '?' -> sb.append('.');
                // Escape regex metacharacters so a literal '.' in an FQN pattern
                // stays literal rather than matching any character.
                case '.', '\\', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|' ->
                        sb.append('\\').append(c);
                default -> sb.append(c);
            }
        }
        return Pattern.compile(sb.toString());
    }

    private static String simpleName(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot < 0 ? fqn : fqn.substring(dot + 1);
    }

    private static String simpleNames(List<String> fqns) {
        return fqns.stream().map(GameTestConfigurator::simpleName).collect(Collectors.joining(", "));
    }

    /**
     * Logs (at task time, before the launch) what the focus / skip / {@code -P}
     * filtering resolved to for one side, and warns when an explicit {@code -P}
     * filter matched nothing. A no-op when nothing is filtering (plain full run),
     * so an unfiltered run stays quiet.
     */
    private static void logSelection(Logger log, String taskName, File scanJson,
                                     String scanField, String filterSpec) {
        List<String> all = readField(scanJson, scanField);
        List<String> only = readField(scanJson, "onlyGameTests");
        List<String> disabled = readField(scanJson, "disabledGameTests");
        List<String> selected = selectTests(all, only, disabled, filterSpec);

        if (filterSpec != null && !filterSpec.isBlank()) {
            if (selected.isEmpty()) {
                log.warn("[allay] {} -P{}={} matched none of: {}. Running zero tests.",
                        taskName, TEST_FILTER_PROPERTY, filterSpec, simpleNames(all));
            } else {
                log.lifecycle("[allay] {}: -P{}={} → running {} of {}: {}",
                        taskName, TEST_FILTER_PROPERTY, filterSpec, selected.size(),
                        all.size(), simpleNames(selected));
            }
            return;
        }
        Set<String> onlySet = new HashSet<>(only);
        Set<String> disabledSet = new HashSet<>(disabled);
        long focus = all.stream().filter(onlySet::contains).count();
        long skip = all.stream().filter(disabledSet::contains).count();
        if (focus > 0 || skip > 0) {
            log.lifecycle("[allay] {}: running {} of {} (@Only {}, @Disabled {}): {}",
                    taskName, selected.size(), all.size(), focus, skip, simpleNames(selected));
        }
    }

    /**
     * Throw a {@link VerificationException} if the scan + {@code @Only} /
     * {@code @Disabled} / {@code -P} filter resolve to zero tests for this side —
     * so a test task aborts BEFORE launching a JVM that would have nothing to run
     * (or no harness wired at all), rather than booting a server that just idles.
     * The message distinguishes "no tests discovered" from "the {@code -P} filter
     * matched nothing".
     */
    static void failIfNoTests(String taskName, String mode, File scanJson, String scanField, String filterSpec) {
        List<String> all = readField(scanJson, scanField);
        List<String> selected = selectTests(all, readField(scanJson, "onlyGameTests"),
                readField(scanJson, "disabledGameTests"), filterSpec);
        if (!selected.isEmpty()) {
            return;
        }
        if (filterSpec != null && !filterSpec.isBlank()) {
            throw new VerificationException(taskName + ": -P" + TEST_FILTER_PROPERTY + "=" + filterSpec
                    + " matched none of the discovered tests"
                    + (all.isEmpty() ? "" : " (" + simpleNames(all) + ")") + " — nothing to run.");
        }
        String annotation = "server".equals(mode) ? "@ServerGameTest" : "@ClientGameTest";
        throw new VerificationException(taskName + ": no " + annotation + " tests were found to run. Add a "
                + annotation + " class to the gametest source set (and the "
                + "gametestImplementation(trove-<loader>-gametest) dependency if the harness isn't wired yet).");
    }

    /**
     * Whether a Fabric consumer's {@code fabric.mod.json} {@code environment} excludes
     * the given test side — {@code "client"} excludes a {@code server} run, {@code "server"}
     * excludes a {@code client} run. Fabric does not load such a mod on the excluded side,
     * so the relocated trove-gametest harness can't resolve the consumer's relocated
     * trove-common ({@code ServerLifecycle}/{@code ClientLifecycle}) and the run would crash;
     * the side is skipped instead (NeoForge/Forge load both sides and still run it). A
     * missing/unreadable manifest or {@code "*"} → not excluded (run as before).
     */
    private static boolean fabricEnvironmentExcludesSide(File manifest, String mode) {
        if (manifest == null || !manifest.isFile()) {
            return false;
        }
        String environment;
        try {
            JsonElement root = JsonParser.parseString(Files.readString(manifest.toPath()));
            environment = root.isJsonObject() && root.getAsJsonObject().has("environment")
                    ? root.getAsJsonObject().get("environment").getAsString()
                    : "*";
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return ("server".equals(mode) && "client".equals(environment))
                || ("client".equals(mode) && "server".equals(environment));
    }

    /**
     * Reads a named JSON string-array field from the gametest scan output.
     * Returns an empty list when the file is missing or the field is absent /
     * not an array — an empty {@code tests.json} is a valid "no tests" state.
     */
    static List<String> readField(File scanJson, String field) {
        List<String> values = new ArrayList<>();
        if (scanJson == null || !scanJson.isFile()) {
            return values;
        }
        try {
            JsonElement root = JsonParser.parseString(Files.readString(scanJson.toPath()));
            if (!root.isJsonObject()) {
                return values;
            }
            JsonObject obj = root.getAsJsonObject();
            JsonElement arr = obj.get(field);
            if (arr == null || !arr.isJsonArray()) {
                return values;
            }
            for (JsonElement el : (JsonArray) arr) {
                values.add(el.getAsString());
            }
        } catch (IOException e) {
            throw new RuntimeException(
                    "Could not read annotation scan output for game tests from " + scanJson, e);
        }
        return values;
    }

    // ----- runClientGameTests end-of-run overview -----

    /** Width (chars) of the summary box's rule lines. */
    private static final int SUMMARY_WIDTH = 72;

    /**
     * One test's result, parsed from a {@code <testcase>} in trove-gametest's
     * JUnit-XML report: the test class FQN, its duration in seconds, whether it
     * passed (no {@code <failure>} child), and the failure message if it didn't.
     */
    record TestOutcome(String name, double seconds, boolean passed, String failureMessage) {
    }

    /** Delete every {@code TEST-*.xml} JUnit report in {@code dir} (best-effort). */
    private static void deleteReports(File dir) {
        File[] reports = dir.listFiles((d, n) -> n.startsWith("TEST-") && n.endsWith(".xml"));
        if (reports != null) {
            for (File report : reports) {
                report.delete();
            }
        }
    }

    private static void deleteRecursively(File dir) {
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        dir.delete();
    }

    /**
     * Surface the screenshot-golden story of a finished run: the per-shot
     * failure artifacts trove-gametest wrote under
     * {@code <reportDir>/screenshots/<TestClass>/<shot>/} (actual / expected /
     * diff PNGs), and — in {@code -PupdateGoldens} mode — the
     * {@code updated-goldens.txt} manifest, so an update run is never mistaken
     * for a verification run. No-op when the run took no screenshots.
     */
    static void logScreenshotResults(Logger log, File reportDir) {
        File screenshotsRoot = new File(reportDir, "screenshots");

        File updatedManifest = new File(screenshotsRoot, "updated-goldens.txt");
        if (updatedManifest.isFile()) {
            List<String> updated;
            try {
                updated = java.nio.file.Files.readAllLines(updatedManifest.toPath()).stream()
                        .filter(line -> !line.isBlank())
                        .toList();
            } catch (IOException e) {
                log.warn("Could not read {}: {}", updatedManifest, e.getMessage());
                updated = List.of();
            }
            if (!updated.isEmpty()) {
                log.lifecycle("{} golden(s) updated — review + commit the changed PNGs:", updated.size());
                for (String path : updated) {
                    log.lifecycle("  UPDATED {}", path);
                }
            }
        }

        File[] testDirs = screenshotsRoot.listFiles(File::isDirectory);
        if (testDirs == null) {
            return;
        }
        for (File testDir : testDirs) {
            File[] shotDirs = testDir.listFiles(File::isDirectory);
            if (shotDirs == null) {
                continue;
            }
            for (File shotDir : shotDirs) {
                String[] artifacts = shotDir.list((d, n) -> n.endsWith(".png"));
                if (artifacts != null && artifacts.length > 0) {
                    java.util.Arrays.sort(artifacts);
                    log.lifecycle("Screenshot artifacts for {}/{}: {} ({})",
                            testDir.getName(), shotDir.getName(), shotDir.getAbsolutePath(),
                            String.join(", ", artifacts));
                }
            }
        }
    }

    /**
     * Parse every {@code TEST-*.xml} JUnit report in {@code reportDir} into a flat,
     * scan-ordered list of outcomes. Returns empty when the dir is absent or holds
     * no reports — e.g. the run crashed before writing one. A single unparseable
     * report is skipped with a warning rather than failing the whole summary.
     */
    static List<TestOutcome> readOutcomes(File reportDir, Logger log) {
        List<TestOutcome> outcomes = new ArrayList<>();
        File[] reports = reportDir.listFiles((d, n) -> n.startsWith("TEST-") && n.endsWith(".xml"));
        if (reports == null) {
            return outcomes;
        }
        Arrays.sort(reports); // stable, suite-name order across multiple reports
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        try {
            // We only ever parse our own trusted, locally-written reports, but keep
            // DOCTYPE off as a matter of hygiene (no external entity resolution).
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (ParserConfigurationException ignored) {
            // Feature unsupported on this parser — proceed with defaults.
        }
        for (File report : reports) {
            try {
                Document doc = factory.newDocumentBuilder().parse(report);
                NodeList cases = doc.getElementsByTagName("testcase");
                for (int i = 0; i < cases.getLength(); i++) {
                    Element testcase = (Element) cases.item(i);
                    NodeList failures = testcase.getElementsByTagName("failure");
                    boolean passed = failures.getLength() == 0;
                    String message = passed ? null
                            : ((Element) failures.item(0)).getAttribute("message");
                    outcomes.add(new TestOutcome(
                            testcase.getAttribute("name"),
                            parseSeconds(testcase.getAttribute("time")),
                            passed,
                            message));
                }
            } catch (Exception e) {
                log.warn("[allay] could not parse game-test report {}: {}", report, e.toString());
            }
        }
        return outcomes;
    }

    private static double parseSeconds(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0.0;
        }
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }

    /**
     * Log the end-of-run overview: a ruled box listing each test (simple name,
     * PASS/FAIL, duration; failures annotated with their message) followed by a
     * totals line. Lifecycle-level, so it shows on a default Gradle run.
     */
    static void logSummary(Logger log, String taskName, String mode, List<TestOutcome> outcomes) {
        String rule = "─".repeat(SUMMARY_WIDTH);
        StringBuilder sb = new StringBuilder("\n");
        sb.append(rule).append('\n');
        sb.append("  ").append(taskName).append(" — ").append(mode).append(" game test results\n");
        sb.append(rule).append('\n');
        if (outcomes.isEmpty()) {
            sb.append("  (no tests ran)\n");
        } else {
            int nameCol = Math.min(48, outcomes.stream()
                    .mapToInt(o -> simpleName(o.name()).length()).max().orElse(0));
            for (TestOutcome o : outcomes) {
                sb.append("  ")
                        .append(o.passed() ? "✓ PASS" : "✗ FAIL")
                        .append("  ").append(fit(simpleName(o.name()), nameCol))
                        .append("  ").append(String.format("%7.2fs", o.seconds()))
                        .append('\n');
                if (!o.passed() && o.failureMessage() != null && !o.failureMessage().isBlank()) {
                    sb.append("            ")
                            .append(truncate(o.failureMessage().strip(), SUMMARY_WIDTH - 12))
                            .append('\n');
                }
            }
        }
        long passed = outcomes.stream().filter(TestOutcome::passed).count();
        long failed = outcomes.size() - passed;
        double total = outcomes.stream().mapToDouble(TestOutcome::seconds).sum();
        sb.append(rule).append('\n');
        sb.append(String.format("  %d test%s · %d passed · %d failed · %.2fs%n",
                outcomes.size(), outcomes.size() == 1 ? "" : "s", passed, failed, total));
        sb.append(rule);
        log.lifecycle(sb.toString());
    }

    /** Right-pad to {@code width}, or truncate with an ellipsis if longer. */
    private static String fit(String s, int width) {
        if (s.length() > width) {
            return truncate(s, width);
        }
        return s + " ".repeat(width - s.length());
    }

    /** Truncate to {@code width} chars, marking elision with a trailing ellipsis. */
    private static String truncate(String s, int width) {
        if (s.length() <= width) {
            return s;
        }
        return width <= 1 ? s.substring(0, width) : s.substring(0, width - 1) + "…";
    }
}
