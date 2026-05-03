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
 * Verifies the {@code populateModResources} task is registered correctly
 * and respects library mode. The actual lang merge / mixin config gen /
 * manifest patching behavior is exhaustively unit-tested
 * ({@code LangFileMergerTest}, {@code MixinConfigGeneratorTest},
 * {@code FabricManifestPatcherTest}); end-to-end execution would require
 * Phase 5's network-dependent game artifacts to satisfy the
 * {@code processAnnotations → compileJava} chain, so it stays out of CI.
 */
class ResourcesConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void populateModResourcesRegisteredUnderAllayGroup() throws IOException {
        writeBuild("");
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("populateModResources"),
                "populateModResources task registered: " + out);
    }

    @Test
    void populateModResourcesEnabledByDefault() throws IOException {
        writeBuild("""
                tasks.register("printState") {
                    val pmr = tasks.named("populateModResources")
                    doLast { println("ENABLED: " + pmr.get().enabled) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: true"));
    }

    @Test
    void populateModResourcesDisabledInLibraryMode() throws IOException {
        writeBuild("""
                allay {
                    configureForLibrary()
                }
                tasks.register("printState") {
                    val pmr = tasks.named("populateModResources")
                    doLast { println("ENABLED: " + pmr.get().enabled) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: false"),
                "configureForLibrary() disables populateModResources per SPEC §4.5: " + out);
    }

    @Test
    void processResourcesDependsOnPopulateModResources() throws IOException {
        writeBuild("""
                tasks.register("printDeps") {
                    val pr = tasks.named("processResources")
                    doLast {
                        val deps = pr.get().taskDependencies.getDependencies(pr.get()).map { it.name }
                        println("DEPS: " + deps)
                    }
                }
                """);
        String out = run("printDeps").getOutput();
        assertTrue(out.contains("populateModResources"),
                "processResources depends on populateModResources: " + out);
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
                "rootProject.name = \"allay-resources-test\"\n");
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
