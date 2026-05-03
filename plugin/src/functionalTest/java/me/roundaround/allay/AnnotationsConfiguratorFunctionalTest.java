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
 * Verifies the {@code processAnnotations} task is registered under the
 * Allay group and respects the {@code AnnotationsExtension} feature
 * gating. Doesn't actually execute the task — that would require
 * Phase 5's network-dependent game artifacts to satisfy the
 * {@code compileJava} dependency edge. The bytecode-scanning behavior
 * is exhaustively unit-tested in {@code ClassFileScannerTest}.
 */
class AnnotationsConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void processAnnotationsRegisteredUnderAllayGroup() throws IOException {
        writeBuild("");
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("processAnnotations"),
                "processAnnotations task registered: " + out);
    }

    @Test
    void processAnnotationsEnabledByDefault() throws IOException {
        writeBuild("""
                tasks.register("printState") {
                    val pa = tasks.named("processAnnotations")
                    doLast { println("ENABLED: " + pa.get().enabled) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: true"),
                "Annotations on by default: " + out);
    }

    @Test
    void processAnnotationsDisabledWhenAnnotationsFeatureFlippedOff() throws IOException {
        writeBuild("""
                allay {
                    annotations { setEnabled(false) }
                }
                tasks.register("printState") {
                    val pa = tasks.named("processAnnotations")
                    doLast { println("ENABLED: " + pa.get().enabled) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: false"),
                "Parent annotations.setEnabled(false) propagates to processAnnotations: " + out);
    }

    @Test
    void processAnnotationsDisabledWhenAllChildrenDisabledIndividually() throws IOException {
        writeBuild("""
                allay {
                    annotations {
                        entrypoints { setEnabled(false) }
                        mixins { setEnabled(false) }
                        injectedInterfaces { setEnabled(false) }
                    }
                }
                tasks.register("printState") {
                    val pa = tasks.named("processAnnotations")
                    doLast { println("ENABLED: " + pa.get().enabled) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: false"),
                "All children off → parent effective state false → task disabled: " + out);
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
                "rootProject.name = \"allay-annotations-test\"\n");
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
