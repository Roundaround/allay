package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code bootstrapLoaderSubprojects} (TASKS.md "Loader matrix") — exercises
 * the developer-convenience scaffolding task that creates {@code fabric/},
 * {@code neoforge/}, {@code forge/} subdirs for a multi-loader mod build.
 * The task must:
 *
 * <ul>
 *   <li>be registered even when the umbrella project sits in
 *       {@code allay_disabled=true} (the typical multi-loader umbrella
 *       shape — an umbrella has no loader of its own);</li>
 *   <li>create each loader's {@code build.gradle.kts} +
 *       {@code gradle.properties} + source dirs from scratch;</li>
 *   <li>be idempotent (skip an already-existing loader dir).</li>
 * </ul>
 */
class BootstrapConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void bootstrapTaskCreatesAllThreeLoaderSubprojects() throws IOException {
        writeUmbrellaProject();

        BuildResult result = run("bootstrapLoaderSubprojects");
        String out = result.getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"), out);

        for (String loader : new String[]{"fabric", "neoforge", "forge"}) {
            Path dir = projectDir.toPath().resolve(loader);
            assertTrue(Files.isDirectory(dir),
                    "Loader subproject dir created: " + dir);
            assertTrue(Files.isDirectory(dir.resolve("src/main/java")),
                    "src/main/java created for " + loader);
            assertTrue(Files.isDirectory(dir.resolve("src/main/resources")),
                    "src/main/resources created for " + loader);

            String buildScript = Files.readString(dir.resolve("build.gradle.kts"));
            assertTrue(buildScript.contains("id(\"me.roundaround.allay\")"),
                    "build.gradle.kts applies Allay for " + loader + ": " + buildScript);

            String props = Files.readString(dir.resolve("gradle.properties"));
            assertEquals("loader=" + loader + System.lineSeparator(),
                    props.replace("\r\n", System.lineSeparator()).replace("\n", System.lineSeparator()),
                    "gradle.properties sets loader=" + loader);
        }

        // Final hint about settings.gradle.kts goes out at lifecycle level.
        assertTrue(out.contains("Add `include(\"fabric\", \"neoforge\", \"forge\")`"),
                "Logs the settings.gradle.kts hint: " + out);
    }

    @Test
    void bootstrapTaskIsIdempotentAndSkipsExistingLoaderDirs() throws IOException {
        writeUmbrellaProject();

        // Pre-create fabric/ with sentinel content; the task must leave it alone.
        Path fabricDir = projectDir.toPath().resolve("fabric");
        Files.createDirectories(fabricDir);
        Files.writeString(fabricDir.resolve("sentinel.txt"), "do not touch");

        BuildResult result = run("bootstrapLoaderSubprojects");
        String out = result.getOutput();

        assertTrue(out.contains("Skipping fabric"),
                "Existing fabric/ is reported as skipped: " + out);
        assertEquals("do not touch",
                Files.readString(fabricDir.resolve("sentinel.txt")),
                "Pre-existing content in fabric/ left untouched");
        assertFalse(Files.exists(fabricDir.resolve("build.gradle.kts")),
                "Skipped loader gets no build.gradle.kts written");

        // The other two should still be created normally.
        assertTrue(Files.exists(projectDir.toPath().resolve("neoforge/build.gradle.kts")),
                "neoforge/ still bootstrapped");
        assertTrue(Files.exists(projectDir.toPath().resolve("forge/build.gradle.kts")),
                "forge/ still bootstrapped");
    }

    @Test
    void bootstrapTaskAvailableUnderAllayDisabledUmbrella() throws IOException {
        // Umbrella project mode — allay_disabled=true with no other required
        // properties. The bootstrap task must still be registered; everything
        // else stays gated behind the disabled-mode return.
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-bootstrap-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);
        write(new File(projectDir, "gradle.properties"), "allay_disabled=true\n");

        BuildResult result = run("bootstrapLoaderSubprojects");
        assertTrue(result.getOutput().contains("BUILD SUCCESSFUL"), result.getOutput());
        assertTrue(Files.isDirectory(projectDir.toPath().resolve("fabric")),
                "Bootstrap ran under allay_disabled umbrella");
    }

    private void writeUmbrellaProject() throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-bootstrap-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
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
