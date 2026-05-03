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
 * Verifies the {@code allay_disabled=true} chain-level gate. Use case
 * (SPEC §3.2): a multi-loader subproject — most often NeoForge or Forge —
 * temporarily shelved while its loader catches up to the parent project's
 * {@code minecraft_version}. The disabled subproject still appears in the
 * IDE and can be edited, but doesn't participate in builds and doesn't
 * fail validation when its required properties are stale or absent.
 */
class AllayDisabledFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void disabledSubprojectAppliesJavaLibraryAndSkipsAllayConfigurators() throws IOException {
        // Required properties intentionally absent — the gate should suppress validation.
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-disabled-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);
        write(new File(projectDir, "gradle.properties"), "allay_disabled=true\n");

        BuildResult result = run("tasks", "--group", "Allay", "--all");

        String out = result.getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"),
                "Disabled subproject builds successfully without required properties: " + out);
        assertTrue(out.contains("Allay disabled for this project"),
                "Plugin emits the disabled-state lifecycle log: " + out);

        // No Allay-registered tasks should appear.
        for (String allayTask : new String[]{
                "fetchVersionManifest", "fetchVersionMetadata", "fetchGameJars",
                "fetchAssetIndex", "fetchAssets", "resolveGameLibraries", "extractNatives",
                "cleanGameArtifacts", "runClient", "runServer",
                "generateConstants", "processAnnotations"}) {
            assertFalse(out.contains(allayTask),
                    "Allay task '" + allayTask + "' should not be registered when disabled: " + out);
        }
    }

    @Test
    void disabledSubprojectStillExposesJavaLibraryTasks() throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-disabled-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);
        write(new File(projectDir, "gradle.properties"), "allay_disabled=true\n");

        // Standard java-library tasks should be present so the IDE / source set wiring works.
        BuildResult result = run("tasks", "--all");
        String out = result.getOutput();
        assertTrue(out.contains("compileJava"),
                "java-library still applied → compileJava registered: " + out);
        assertTrue(out.contains("jar"),
                "java-library still applied → jar registered: " + out);
    }

    @Test
    void enabledSubprojectStillRequiresProperties() throws IOException {
        // Sanity check: the gate doesn't accidentally suppress validation when disabled
        // is unset / false. Missing required properties must still fail.
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-disabled-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);
        // No gradle.properties — and no allay_disabled property either.

        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments("help")
                .withProjectDir(projectDir)
                .buildAndFail();

        String out = result.getOutput();
        assertTrue(out.contains("group_id"),
                "Required-property failure still fires when allay_disabled isn't set: " + out);
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
