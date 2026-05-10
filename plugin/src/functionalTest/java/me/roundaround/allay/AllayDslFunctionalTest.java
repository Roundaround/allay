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
 * Verifies that every documented {@code allay { … }} sub-block parses and
 * evaluates without errors in a real consumer build. Phase 3 has no
 * downstream behavior to verify, so these tests just lock in the DSL
 * shape — future phases will extend them with assertions about how
 * downstream tasks consume the configured state.
 */
class AllayDslFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void fullDslEvaluatesUnderConfigurationCache() throws IOException {
        writeSettings();
        writeGradleProperties("library_id=me.roundaround:roundalib\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    library {
                        // Library identity is set via the `library_id` property
                        // (see writeGradleProperties below) — not the DSL.
                        version = "1.0.0"
                        local = true
                        perLoader = false
                        modules.set(setOf("core", "gui"))
                        moduleDependencies.set(mapOf(
                            "config-gui" to setOf("config", "gui")
                        ))
                    }

                    constants {
                        put("FOO", 42)
                        put("BAR", "hello")
                    }

                    variants {
                        create("ALPHA", "BETA")
                    }

                    annotations {
                        entrypoints { setEnabled(false) }
                        mixins { setEnabled(true) }
                        injectedInterfaces { setEnabled(true) }
                    }

                    modrinth {
                        projectId = "abc123"
                        dependencies {
                            required("P7dR8mSH")
                            optional("mOgUt4GM")
                        }
                    }

                    curseforge {
                        projectId = 306612
                        dependencies {
                            required(306612)
                        }
                    }

                    release {
                        sourcesJar = true
                        versionType = "beta"
                        gameVersions.set(listOf("26.1", "26.1.1"))
                        loaders.set(listOf("fabric"))
                    }
                }
                """);

        BuildResult result = run("help", "--configuration-cache", "--warning-mode=fail");

        assertTrue(result.getOutput().contains("BUILD SUCCESSFUL"),
                "Full DSL should evaluate cleanly: " + result.getOutput());
    }

    @Test
    void configureForLibraryFlagAcceptsNoArguments() throws IOException {
        writeSettings();
        writeGradleProperties();
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    configureForLibrary()
                }
                """);

        BuildResult result = run("help", "--configuration-cache", "--warning-mode=fail");
        assertTrue(result.getOutput().contains("BUILD SUCCESSFUL"));
    }

    @Test
    void emptyAllayBlockIsValid() throws IOException {
        writeSettings();
        writeGradleProperties();
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                }
                """);

        BuildResult result = run("help", "--configuration-cache", "--warning-mode=fail");
        assertTrue(result.getOutput().contains("BUILD SUCCESSFUL"));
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
        write(new File(projectDir, "settings.gradle.kts"), "rootProject.name = \"allay-dsl-test\"\n");
    }

    private void writeGradleProperties() throws IOException {
        writeGradleProperties("");
    }

    private void writeGradleProperties(String extra) throws IOException {
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """ + extra);
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
