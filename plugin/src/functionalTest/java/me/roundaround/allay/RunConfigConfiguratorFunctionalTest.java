package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the canonical {@code runClient} / {@code runServer} JavaExec
 * tasks are wired correctly: the right main classes, working directory,
 * dependency edges, and JVM/program argument shape. Doesn't
 * actually launch Minecraft — that would need real game artifacts and
 * isn't appropriate for CI.
 */
class RunConfigConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void runClientAndRunServerTasksRegistered() throws IOException {
        writeBuild("");
        BuildResult result = run("tasks", "--all");
        String out = result.getOutput();
        assertTrue(out.contains("runClient"), "runClient task registered: " + out);
        assertTrue(out.contains("runServer"), "runServer task registered: " + out);
        assertTrue(out.contains("runClientAuthenticated"),
                "runClientAuthenticated sibling registered on every loader: " + out);
        assertTrue(out.contains("runClientNoMod") && out.contains("runServerNoMod"),
                "no-mod siblings registered: " + out);
        assertTrue(out.contains("allayLogin") && out.contains("allayLogout")
                        && out.contains("allayWhoami"),
                "account-management tasks registered: " + out);
    }

    @Test
    void runClientNoModSkipsConsumerSourceSetOutputAndAssembleDep() throws IOException {
        // After the Fabric unification routed runClient through the
        // production-install pipeline, the JavaExec classpath is
        // partly backed by parseLaunchProfile.flatMap(getClasspathFile)
        // which locks "task must have completed" on resolution paths
        // that don't include parseLaunchProfile. The probe below can't
        // materialize task.classpath.files for that reason, so it
        // verifies the no-mod variant by its observable side effects
        // instead: (a) the assemble dependency is dropped (no mod JAR
        // needed when the consumer's mod isn't loaded), and (b) the
        // description carries the "WITHOUT the consumer's mod loaded"
        // hint. The classes/resources/libBundle exclusion that the
        // no-mod variant actually performs is structural; the
        // assemble-dependency-skip + the description text are the
        // observable user-facing markers.
        writeBuild("""
                tasks.register("printRunClientNoMod") {
                    val rc = tasks.named<JavaExec>("runClientNoMod")
                    doLast {
                        val noModTask = rc.get()
                        val deps = noModTask.taskDependencies.getDependencies(noModTask).map { it.name }.sorted()
                        println("DEPENDS_ON: " + deps)
                        println("DESC: " + noModTask.description)
                    }
                }
                """);

        String out = run("printRunClientNoMod").getOutput();
        assertFalse(out.contains("assemble"),
                "no-mod variants skip the assemble dependency (no mod JAR needed): " + out);
        assertTrue(out.contains("fetchAssets") && out.contains("extractNatives"),
                "no-mod variants still depend on game-artifact tasks: " + out);
        assertTrue(out.contains("installProductionLoaderClient")
                        && out.contains("parseLaunchProfile"),
                "no-mod variants depend on the production-install pipeline (Fabric unification): " + out);
        assertTrue(out.contains("DESC: ") && out.contains("WITHOUT the consumer's mod loaded"),
                "no-mod description mentions the missing-mod intent: " + out);
    }

    @Test
    void runClientAuthenticatedSwapsPlaceholderForAuthArgProvider() throws IOException {
        // The auth sibling differs from the canonical runClient in
        // exactly one structural place: an AuthenticatedRunArgsProvider
        // is appended to argumentProviders. Both tasks share the same
        // launch-profile-derived mainClass / classpath / arg-provider
        // setup, which routes through parseLaunchProfile.flatMap(...)
        // chains — un-probable from a doLast that doesn't depend on
        // parseLaunchProfile. The assertion below inspects providers
        // by type rather than calling .asArguments() (which would
        // trigger the manifest read and fail the probe).
        writeBuild("""
                tasks.register("printRunClientAuth") {
                    val rc = tasks.named<JavaExec>("runClientAuthenticated")
                    val rcPlain = tasks.named<JavaExec>("runClient")
                    doLast {
                        val authTask = rc.get()
                        val plainTask = rcPlain.get()
                        val authProviderNames = authTask.argumentProviders.map { it::class.simpleName }
                        val plainProviderNames = plainTask.argumentProviders.map { it::class.simpleName }
                        println("AUTH_PROVIDERS: " + authProviderNames)
                        println("PLAIN_PROVIDERS: " + plainProviderNames)
                        println("AUTH_ARGS: " + authTask.args)
                    }
                }
                """);

        String out = run("printRunClientAuth").getOutput();
        assertTrue(out.contains("AuthenticatedRunArgsProvider"),
                "AuthenticatedRunArgsProvider attached to the auth sibling: " + out);
        assertFalse(out.lines()
                        .filter(l -> l.startsWith("PLAIN_PROVIDERS:"))
                        .anyMatch(l -> l.contains("AuthenticatedRunArgsProvider")),
                "AuthenticatedRunArgsProvider NOT attached to the plain runClient: " + out);
        // Placeholder identity must NOT be on the explicit args list —
        // the launch-profile path emits identity flags via the gameArgs
        // provider, and the auth path uses gameArgsExcludingAuth so
        // AuthenticatedRunArgsProvider is the sole identity source.
        assertFalse(out.contains("--username, Player"),
                "auth sibling must NOT carry placeholder Player identity in args: " + out);
        assertFalse(out.contains("--accessToken, 0"),
                "auth sibling must NOT carry placeholder access token in args: " + out);
    }

    @Test
    void runClientWiredThroughLaunchProfileForFabric() throws IOException {
        // Pre-Fabric-unification, the Fabric runClient hand-rolled its
        // own mainClass + JVM args + program args via LoaderProfile
        // lookups, so this test asserted "mainClass = KnotClient",
        // "-Djava.library.path=...", "--gameDir / --assetIndex". After
        // the unification (commit 2ac640e), Fabric runs through the
        // same parseLaunchProfile → configureFromLaunchProfile chain
        // as NeoForge / Forge, so those values come from the launch
        // profile manifest at task-execution time. Reading them from
        // a probe that doesn't depend on parseLaunchProfile is no
        // longer possible (the flatMap chains lock task-completion).
        //
        // The structural assertions stay: working dir is run/, the
        // hardcoded JVM args land on jvmArgs, and the task dependsOn
        // the install + parseLaunchProfile pair. End-to-end mainClass /
        // arg-shape coverage on Fabric lives in
        // scripts/maintainer-smoke.md.
        writeBuild("""
                tasks.register("printRunClient") {
                    val rc = tasks.named<JavaExec>("runClient")
                    doLast {
                        val task = rc.get()
                        println("WORKING_DIR: " + task.workingDir.name)
                        println("JVM_ARGS: " + task.jvmArgs)
                        val deps = task.taskDependencies.getDependencies(task).map { it.name }.sorted()
                        println("DEPENDS_ON: " + deps)
                    }
                }
                """);

        String out = run("printRunClient").getOutput();
        assertTrue(out.contains("WORKING_DIR: run"),
                "working dir is {projectDir}/run/: " + out);
        assertTrue(out.contains("-Xmx2G"));
        assertTrue(out.contains("-Dfabric.development=true"));
        assertTrue(out.contains("assemble"), "depends on assemble");
        assertTrue(out.contains("fetchAssets"), "depends on fetchAssets");
        assertTrue(out.contains("extractNatives"), "depends on extractNatives");
        assertTrue(out.contains("installProductionLoaderClient"),
                "depends on installProductionLoaderClient (Fabric unification): " + out);
        assertTrue(out.contains("parseLaunchProfile"),
                "depends on parseLaunchProfile (Fabric unification): " + out);
    }

    @Test
    void runServerHasNoguiFlagAndExpectedDependencies() throws IOException {
        // Same observation as the client test above: the launch-
        // profile-derived mainClass / arg providers can't be probed
        // without depending on parseLaunchProfile. The nogui flag IS
        // appended to task.args directly, so it stays observable.
        // Bare `nogui`, not `--nogui`: AL-058 runs the Fabric server as
        // KnotServer against the vanilla server jar, and the client
        // profile's game args trip the dedicated-server arg parser.
        writeBuild("""
                tasks.register("printRunServer") {
                    val rs = tasks.named<JavaExec>("runServer")
                    doLast {
                        val task = rs.get()
                        println("ARGS: " + task.args)
                        val deps = task.taskDependencies.getDependencies(task).map { it.name }.sorted()
                        println("DEPENDS_ON: " + deps)
                    }
                }
                """);

        String out = run("printRunServer").getOutput();
        assertTrue(out.contains("ARGS: [nogui]"), "server has the bare nogui flag: " + out);
        assertTrue(out.contains("assemble") && out.contains("fetchAssets") && out.contains("extractNatives"),
                "all expected dependencies present: " + out);
        assertTrue(out.contains("installProductionLoaderClient")
                        && out.contains("parseLaunchProfile"),
                "server task depends on install + parseLaunchProfile (Fabric unification): " + out);
    }

    @Test
    void neoforgeAndForgeRunClientRegisteredAsJavaExec() throws IOException {
        // NeoForge / Forge runClient/runServer derive mainClass + jvm args
        // + game args from the production install's launch profile at task
        // execution time (LaunchProfileArgs). The values are not config-
        // time-knowable, so this test asserts only that the tasks are
        // registered with the right type + the install dependencies the
        // launch wiring needs. End-to-end mainClass / arg shape lives in
        // maintainer-smoke.md (requires the real installer + launch
        // profile to be resolved).
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-runs-loader-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                tasks.register("printRunDeps") {
                    val rc = tasks.named<JavaExec>("runClient")
                    doLast {
                        val task = rc.get()
                        task.taskDependencies.getDependencies(task).forEach { dep ->
                            println("DEP: " + dep.name)
                        }
                        println("JVM_ARGS: " + task.jvmArgs)
                    }
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=21.0.0
                loader=neoforge
                """);

        String out = run("printRunDeps").getOutput();
        assertTrue(out.contains("DEP: parseLaunchProfile"),
                "runClient dependsOn parseLaunchProfile: " + out);
        assertTrue(out.contains("DEP: installProductionLoaderClient"),
                "runClient dependsOn installProductionLoaderClient: " + out);
        assertTrue(out.contains("-Dfml.production=false"), "runClient carries the dev flag: " + out);
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private void writeBuild(String extraScript) throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-runs-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                """ + extraScript);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
