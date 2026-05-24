package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the Phase 5 task graph is registered correctly. Doesn't actually
 * run the network fetchers — those would be flaky in CI and are exercised
 * by the unit tests against localhost. This test only checks that the
 * task names + minecraft configuration appear in a real consumer build.
 */
class GameArtifactConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void allPhase5TasksAreRegisteredUnderAllayGroup() throws IOException {
        writeBuild();
        BuildResult result = run("tasks", "--group", "Allay", "--all");
        String out = result.getOutput();

        for (String taskName : new String[]{
                "fetchVersionManifest",
                "fetchVersionMetadata",
                "fetchGameJars",
                "fetchAssetIndex",
                "fetchAssets",
                "resolveGameLibraries",
                "extractNatives",
                "cleanGameArtifacts",
        }) {
            assertTrue(out.contains(taskName),
                    "Task " + taskName + " should be registered: " + out);
        }
    }

    @Test
    void minecraftConfigurationIsCreatedAndExtendedAfterEvaluate() throws IOException {
        writeBuild("""
                tasks.register("printMinecraftConfig") {
                    val configs = configurations
                    doLast {
                        val mc = configs.getByName("minecraft")
                        println("HAS_MINECRAFT: " + mc.name)
                        println("CAN_BE_RESOLVED: " + mc.isCanBeResolved)
                        val compileOnly = configs.getByName("compileOnly")
                        println("COMPILE_ONLY_EXTENDS: " + compileOnly.extendsFrom.map { it.name })
                    }
                }
                """);

        String out = run("printMinecraftConfig").getOutput();
        assertTrue(out.contains("HAS_MINECRAFT: minecraft"));
        assertTrue(out.contains("CAN_BE_RESOLVED: true"));
        assertTrue(out.contains("COMPILE_ONLY_EXTENDS: ") && out.contains("minecraft"),
                "compileOnly should extend minecraft (so consumer compileClasspath sees the game jar): " + out);
    }

    @Test
    void multiSubprojectBuildSharesOneRegisteredFetchTaskSet() throws IOException {
        // Regression for BUG_PARALLEL_SUBPROJECT_GAME_CACHE_RACE.md.
        // A multi-loader umbrella build (one Allay subproject per loader)
        // used to register N independent fetchVersionManifest /
        // fetchVersionMetadata / fetchGameJars tasks, all pointing at the
        // same per-Gradle-user-home cache paths. Gradle 9 flagged the
        // overlapping @OutputFile declarations as undeclared inter-task
        // dependencies and failed the build at task-graph construction.
        //
        // The fix hoists the task set onto the root project: the first
        // applying subproject scaffolds, every sibling re-uses the same
        // TaskProvider. Verify by setting up a three-loader umbrella and
        // asserting (a) the root tasks exist, (b) they are NOT redundantly
        // re-registered on each loader subproject, and (c) running
        // `tasks` succeeds without the validator tripping.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "allay-multi-loader-test"
                include("fabric", "neoforge", "forge")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
        for (String loader : new String[]{"fabric", "neoforge", "forge"}) {
            File loaderDir = new File(projectDir, loader);
            assertTrue(loaderDir.mkdirs() || loaderDir.isDirectory());
            write(new File(loaderDir, "build.gradle.kts"), """
                    plugins { id("me.roundaround.allay") }
                    """);
            write(new File(loaderDir, "gradle.properties"), "loader=" + loader + "\n");
        }
        // Root needs an Allay-applying side-channel since GameArtifactConfigurator
        // hoists onto rootProject. Use allay_disabled so the root itself doesn't
        // need a loader, but Allay still applies and the subproject scaffolding
        // runs.
        write(new File(projectDir, "build.gradle.kts"), """
                plugins { id("me.roundaround.allay") }

                tasks.register("countRootGameTasks") {
                    val unversioned = listOf("fetchVersionManifest", "cleanGameArtifacts")
                    val versioned = listOf(
                        "fetchVersionMetadata", "fetchGameJars",
                        "fetchAssetIndex", "fetchAssets",
                        "resolveGameLibraries", "extractNatives")
                    val rootUnversioned = unversioned.filter {
                        rootProject.tasks.findByName(it) != null
                    }
                    // HoistedTaskNames appends _v<mcVer>; match the prefix.
                    val rootVersioned = versioned.filter { prefix ->
                        rootProject.tasks.names.any { it.startsWith(prefix + "_v") }
                    }
                    val subHits = subprojects.flatMap { sub ->
                        unversioned.filter { sub.tasks.findByName(it) != null }
                            .map { sub.path + ":" + it } +
                        versioned.filter { prefix ->
                            sub.tasks.names.any { it.startsWith(prefix + "_v") }
                        }.map { sub.path + ":" + it + "_v*" }
                    }
                    doLast {
                        rootUnversioned.forEach { println("ROOT_TASK: " + it) }
                        rootVersioned.forEach { println("ROOT_TASK: " + it + "_v*") }
                        subHits.forEach { println("SUB_TASK: " + it) }
                    }
                }
                """);

        BuildResult result = run("countRootGameTasks");
        String out = result.getOutput();
        for (String name : new String[]{"fetchVersionManifest", "cleanGameArtifacts"}) {
            assertTrue(out.contains("ROOT_TASK: " + name),
                    "Root project carries the hoisted " + name + " task: " + out);
        }
        for (String prefix : new String[]{
                "fetchVersionMetadata", "fetchGameJars",
                "fetchAssetIndex", "fetchAssets",
                "resolveGameLibraries", "extractNatives"}) {
            assertTrue(out.contains("ROOT_TASK: " + prefix + "_v*"),
                    "Root project carries the hoisted version-suffixed " + prefix + " task: " + out);
        }
        assertFalse(out.contains("SUB_TASK:"),
                "Hoisted tasks must NOT also appear on loader subprojects: " + out);
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private void writeBuild() throws IOException {
        writeBuild("");
    }

    private void writeBuild(String extraScript) throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-game-test\"\n");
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
