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
 * Verifies the loader-neutral {@code runData} task is registered under the
 * Allay datagen group, respects the {@code datagen { enabled = … }} toggle,
 * and honors the configured {@code outputDir}. Doesn't execute the task —
 * that would require the network-dependent game artifacts (RAW client jar +
 * Mojang libs) to satisfy its classpath/dependency edges. The
 * config-time-only gating is what's under test here; the launcher itself
 * lives in the published trove-datagen library.
 */
class DatagenConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void runDataRegisteredUnderAllayDatagenGroup() throws IOException {
        writeBuild("");
        String out = run("tasks", "--all").getOutput();
        assertTrue(out.contains("runData"),
                "runData task registered: " + out);
    }

    @Test
    void runDataEnabledByDefault() throws IOException {
        writeBuild("""
                tasks.register("printState") {
                    val rd = tasks.named("runData")
                    doLast { println("ENABLED: " + rd.get().enabled) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: true"),
                "Datagen on by default: " + out);
    }

    @Test
    void runDataDisabledWhenDatagenFeatureFlippedOff() throws IOException {
        writeBuild("""
                allay {
                    datagen { enabled = false }
                }
                tasks.register("printState") {
                    val rd = tasks.named("runData")
                    doLast { println("ENABLED: " + rd.get().enabled) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: false"),
                "datagen.enabled = false disables runData: " + out);
    }

    @Test
    void outputDirDefaultsToGeneratedSrc() throws IOException {
        writeBuild("""
                tasks.register("printState") {
                    val dir = allay.datagen.outputDir
                    doLast { println("OUTDIR: " + dir.get()) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("OUTDIR: src/main/generated"),
                "outputDir defaults to src/main/generated: " + out);
    }

    @Test
    void outputDirIsHonoredWhenOverridden() throws IOException {
        writeBuild("""
                allay {
                    datagen { outputDir = "build/customGenerated" }
                }
                tasks.register("printState") {
                    val dir = allay.datagen.outputDir
                    doLast { println("OUTDIR: " + dir.get()) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("OUTDIR: build/customGenerated"),
                "outputDir DSL override honored: " + out);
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
                "rootProject.name = \"allay-datagen-test\"\n");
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
                loader=fabric
                """);
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
