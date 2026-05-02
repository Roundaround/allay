package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;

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
