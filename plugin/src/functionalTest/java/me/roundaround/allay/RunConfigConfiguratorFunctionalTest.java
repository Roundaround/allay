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
 * dependency edges, and JVM/program argument shape (SPEC §5.16). Doesn't
 * actually launch Minecraft — that would need real game artifacts and
 * isn't appropriate for CI.
 */
class RunConfigConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void runClientAndRunServerTasksRegistered() throws IOException {
        writeBuild("");
        BuildResult result = run("tasks", "--group", "Allay", "--all");
        String out = result.getOutput();
        assertTrue(out.contains("runClient"), "runClient task registered: " + out);
        assertTrue(out.contains("runServer"), "runServer task registered: " + out);
        assertTrue(out.contains("runClientAuthenticated"),
                "runClientAuthenticated sibling registered on every loader (AL-032): " + out);
        assertTrue(out.contains("runClientNoMod") && out.contains("runServerNoMod"),
                "no-mod siblings registered (AL-013): " + out);
        assertTrue(out.contains("allayLogin") && out.contains("allayLogout")
                        && out.contains("allayWhoami"),
                "account-management tasks registered (AL-032): " + out);
    }

    @Test
    void runClientNoModSkipsConsumerSourceSetOutputAndAssembleDep() throws IOException {
        writeBuild("""
                tasks.register("printRunClientNoMod") {
                    val rc = tasks.named<JavaExec>("runClientNoMod")
                    val rcMod = tasks.named<JavaExec>("runClient")
                    doLast {
                        val noModTask = rc.get()
                        val withModTask = rcMod.get()
                        // The classpath delta should be exactly the consumer's
                        // source-set output (classes + processed resources).
                        val noModCp = noModTask.classpath.files.map { it.name }.toSet()
                        val withModCp = withModTask.classpath.files.map { it.name }.toSet()
                        val delta = (withModCp - noModCp)
                        println("CP_DELTA: " + delta.sorted())
                        val deps = noModTask.taskDependencies.getDependencies(noModTask).map { it.name }.sorted()
                        println("DEPENDS_ON: " + deps)
                        println("DESC: " + noModTask.description)
                    }
                }
                """);

        String out = run("printRunClientNoMod").getOutput();
        // The mainSourceSet output (a single SourceSetOutput "main" entry,
        // covering both classes and processed resources) is the exact one
        // entry the no-mod variant should omit.
        assertTrue(out.contains("CP_DELTA: [main]"),
                "no-mod classpath omits exactly the consumer's source-set output: " + out);
        assertFalse(out.contains("assemble"),
                "no-mod variants skip the assemble dependency (no mod JAR needed): " + out);
        assertTrue(out.contains("fetchAssets") && out.contains("extractNatives"),
                "no-mod variants still depend on game-artifact tasks: " + out);
        assertTrue(out.contains("DESC: ") && out.contains("WITHOUT the consumer's mod loaded"),
                "no-mod description mentions the missing-mod intent: " + out);
    }

    @Test
    void runClientAuthenticatedSwapsPlaceholderForAuthArgProvider() throws IOException {
        writeBuild("""
                tasks.register("printRunClientAuth") {
                    val rc = tasks.named<JavaExec>("runClientAuthenticated")
                    doLast {
                        val task = rc.get()
                        println("MAIN_CLASS: " + task.mainClass.get())
                        println("PROGRAM_ARGS: " + task.args)
                        val providers = task.argumentProviders.map { it::class.simpleName }
                        println("PROVIDERS: " + providers)
                    }
                }
                """);

        String out = run("printRunClientAuth").getOutput();
        assertTrue(out.contains("MAIN_CLASS: net.fabricmc.loader.impl.launch.knot.KnotClient"),
                "auth sibling still uses the loader's main class: " + out);
        // Placeholder identity must NOT be on the args list — the
        // AuthenticatedRunArgsProvider supplies the real identity at
        // task-execution time.
        assertFalse(out.contains("--username, Player"),
                "auth sibling must NOT carry placeholder Player identity: " + out);
        assertFalse(out.contains("--accessToken, 0"),
                "auth sibling must NOT carry placeholder access token: " + out);
        assertTrue(out.contains("AuthenticatedRunArgsProvider"),
                "AuthenticatedRunArgsProvider attached to the auth sibling: " + out);
    }

    @Test
    void runClientHasFabricKnotClientMainAndExpectedShape() throws IOException {
        writeBuild("""
                tasks.register("printRunClient") {
                    val rc = tasks.named<JavaExec>("runClient")
                    doLast {
                        val task = rc.get()
                        println("MAIN_CLASS: " + task.mainClass.get())
                        println("WORKING_DIR: " + task.workingDir.name)
                        println("JVM_ARGS: " + task.jvmArgs)
                        println("JVM_ARG_PROVIDERS: " + task.jvmArgumentProviders.flatMap { it.asArguments() })
                        println("PROGRAM_ARGS: " + task.args)
                        println("PROGRAM_ARG_PROVIDERS: " + task.argumentProviders.flatMap { it.asArguments() })
                        val deps = task.taskDependencies.getDependencies(task).map { it.name }.sorted()
                        println("DEPENDS_ON: " + deps)
                    }
                }
                """);

        String out = run("printRunClient").getOutput();
        assertTrue(out.contains("MAIN_CLASS: net.fabricmc.loader.impl.launch.knot.KnotClient"),
                "main class points at Fabric's KnotClient: " + out);
        assertTrue(out.contains("WORKING_DIR: run"),
                "working dir is {projectDir}/run/: " + out);
        assertTrue(out.contains("-Xmx2G"));
        assertTrue(out.contains("-Dfabric.development=true"));
        assertTrue(out.contains("-Djava.library.path="),
                "JVM arg provider injects -Djava.library.path: " + out);
        assertTrue(out.contains("--gameDir") && out.contains("--assetIndex"),
                "program args include client-required flags: " + out);
        // Fabric main class IS the launcher — no --launchTarget arg needed.
        assertFalse(out.contains("--launchTarget"),
                "Fabric runs Knot directly; no --launchTarget arg: " + out);
        assertTrue(out.contains("assemble"), "depends on assemble");
        assertTrue(out.contains("fetchAssets"), "depends on fetchAssets");
        assertTrue(out.contains("extractNatives"), "depends on extractNatives");
    }

    @Test
    void runServerHasFabricKnotServerMainAndNoguiFlag() throws IOException {
        writeBuild("""
                tasks.register("printRunServer") {
                    val rs = tasks.named<JavaExec>("runServer")
                    doLast {
                        val task = rs.get()
                        println("MAIN_CLASS: " + task.mainClass.get())
                        println("ARGS: " + task.args)
                        val deps = task.taskDependencies.getDependencies(task).map { it.name }.sorted()
                        println("DEPENDS_ON: " + deps)
                    }
                }
                """);

        String out = run("printRunServer").getOutput();
        assertTrue(out.contains("MAIN_CLASS: net.fabricmc.loader.impl.launch.knot.KnotServer"),
                "main class points at Fabric's KnotServer: " + out);
        assertTrue(out.contains("--nogui"), "server has --nogui flag: " + out);
        assertTrue(out.contains("assemble") && out.contains("fetchAssets") && out.contains("extractNatives"),
                "all expected dependencies present: " + out);
    }

    @Test
    void neoforgeRunClientUsesFmlStartupClassAndDropsLaunchTarget() throws IOException {
        // The TestKit environment can't resolve a real NeoForge userdev JAR
        // (no Maven repo cache, stub loader version), so the userdev runs
        // ValueSource returns an empty map and configureRunTask falls
        // through to the LoaderProfile fallback path. The fallback already
        // carries the post-26.1 main class and a null clientLaunchTarget,
        // so this test asserts the SHAPE of the fallback. End-to-end
        // userdev-driven validation lives in scripts/maintainer-smoke.md
        // because it requires the real userdev artifact.
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-runs-neoforge-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                tasks.register("printRunClient") {
                    val rc = tasks.named<JavaExec>("runClient")
                    doLast {
                        val task = rc.get()
                        println("MAIN_CLASS: " + task.mainClass.get())
                        println("PROGRAM_ARGS: " + task.args)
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

        String out = run("printRunClient").getOutput();
        assertTrue(out.contains("MAIN_CLASS: net.neoforged.fml.startup.Client"),
                "NeoForge 26.1+ runClient main class is fml.startup.Client: " + out);
        assertFalse(out.contains("--launchTarget"),
                "NeoForge 26.1+ drops --launchTarget — fml.startup.Client doesn't accept it: " + out);
        assertTrue(out.contains("-Dfml.production=false"),
                "FML dev marker JVM arg present: " + out);
    }

    @Test
    void forgeRunServerUsesBootstrapLauncherWithLaunchTargetAndNogui() throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-runs-forge-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                tasks.register("printRunServer") {
                    val rs = tasks.named<JavaExec>("runServer")
                    doLast {
                        val task = rs.get()
                        println("MAIN_CLASS: " + task.mainClass.get())
                        println("PROGRAM_ARGS: " + task.args)
                    }
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=51.0.0
                loader=forge
                """);

        String out = run("printRunServer").getOutput();
        assertTrue(out.contains("MAIN_CLASS: cpw.mods.bootstraplauncher.BootstrapLauncher"),
                "Forge runServer main class is BootstrapLauncher: " + out);
        assertTrue(out.contains("--launchTarget"),
                "Forge runServer prepends --launchTarget: " + out);
        assertTrue(out.contains("forgeserveruserdev"),
                "Launch target is forgeserveruserdev: " + out);
        assertTrue(out.contains("--nogui"),
                "Server still passes --nogui: " + out);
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
