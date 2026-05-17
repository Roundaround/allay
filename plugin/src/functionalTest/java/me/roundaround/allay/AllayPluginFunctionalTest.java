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

class AllayPluginFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void appliesCleanlyWithRequiredPropsUnderConfigurationCache() throws IOException {
        writeSettings();
        writeBuild();
        writeGradleProperties("""
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        BuildResult result = run("help", "--configuration-cache", "--warning-mode=fail");

        assertTrue(result.getOutput().contains("BUILD SUCCESSFUL"));
        assertTrue(result.getOutput().contains("Allay v"),
                "Plugin should log its own version at apply time (SPEC §2.1)");
        assertTrue(result.getOutput().contains("Library (None)"),
                "Plugin should log '<libId> (None)' (or 'Library (None)' when library_id is absent) after evaluation (SPEC §2.1)");
    }

    @Test
    void secondInvocationReusesConfigurationCache() throws IOException {
        writeSettings();
        writeBuild();
        writeGradleProperties("""
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        run("help", "--configuration-cache", "--warning-mode=fail");
        BuildResult second = run("help", "--configuration-cache", "--warning-mode=fail");

        assertTrue(second.getOutput().contains("Configuration cache entry reused"),
                "A repeat invocation must reuse the configuration cache (SPEC \"compatible by construction\")");
    }

    @Test
    void failsClearlyWhenRequiredPropertiesAreMissing() throws IOException {
        writeSettings();
        writeBuild();
        // Deliberately no gradle.properties.

        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments("help")
                .withProjectDir(projectDir)
                .buildAndFail();

        String output = result.getOutput();
        for (String required : new String[]{"group_id", "mod_id", "mod_version", "minecraft_version", "loader_version"}) {
            assertTrue(output.contains(required),
                    "Failure message should name missing required property '" + required + "': " + output);
        }
        assertFalse(output.contains("BUILD SUCCESSFUL"));
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private void writeSettings() throws IOException {
        write(new File(projectDir, "settings.gradle.kts"), "rootProject.name = \"allay-functional-test\"\n");
    }

    private void writeBuild() throws IOException {
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);
    }

    private void writeGradleProperties(String content) throws IOException {
        write(new File(projectDir, "gradle.properties"), content);
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
