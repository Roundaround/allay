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

class AllayPluginFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void pluginAppliesInRealBuild() throws IOException {
        write(new File(projectDir, "settings.gradle.kts"), "rootProject.name = \"allay-functional-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);

        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments("help", "--configuration-cache")
                .withProjectDir(projectDir)
                .build();

        assertTrue(result.getOutput().contains("BUILD SUCCESSFUL"));
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
