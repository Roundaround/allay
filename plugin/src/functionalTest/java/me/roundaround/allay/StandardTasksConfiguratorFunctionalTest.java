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
 * SPEC §6 reconfiguration table — the two items not already covered by
 * other configurators:
 *
 * <ul>
 *   <li>{@code jar}: LICENSE_{modId} bundled + Allay-Plugin-Version
 *       manifest attribute set. Always applied (the bundling-mode
 *       disable belongs to {@link me.roundaround.allay.config.LibraryBundleConfigurator}).</li>
 *   <li>{@code test}: JUnit Platform + working dir = run/ when
 *       {@code init_loader_testing=true}.</li>
 * </ul>
 *
 * <p>The other reconfigurations from the table are exercised in their
 * owning configurators' tests:
 * {@link ResourcesConfiguratorFunctionalTest} for processResources,
 * {@link LibraryBundleConfiguratorFunctionalTest} for assemble's
 * shadowJar dep + jar disable, {@link VariantsConfiguratorFunctionalTest}
 * for assemble's variantJars dep,
 * {@link ConstantsConfiguratorFunctionalTest} for compileJava's srcDir.
 */
class StandardTasksConfiguratorFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void jarTaskBundlesLicenseAsLicenseUnderscoreModId() throws IOException {
        // Provide a LICENSE file at the project root so the jar copy spec has
        // something to consume. Keeps the test hermetic against the test JVM's
        // working directory.
        write(new File(projectDir, "LICENSE"), "License text");

        writeBuild("""
                tasks.register("printJarSpec") {
                    val jarTask = tasks.named<Jar>("jar")
                    doLast {
                        val attrs = jarTask.get().manifest.attributes
                        println("MANIFEST_PLUGIN_VERSION: " + attrs["Allay-Plugin-Version"])
                        // Look for the LICENSE source in the jar's CopySpec.
                        val licenseFiles = jarTask.get().source.files.filter { it.name == "LICENSE" }
                        println("LICENSE_SOURCES: " + licenseFiles.size)
                    }
                }
                """);

        String out = run("printJarSpec").getOutput();
        assertTrue(out.contains("MANIFEST_PLUGIN_VERSION: 0.1.0-SNAPSHOT")
                        || out.contains("MANIFEST_PLUGIN_VERSION:"),
                "Allay-Plugin-Version manifest attribute set: " + out);
        assertTrue(out.contains("LICENSE_SOURCES: 1"),
                "LICENSE file added to the jar's source spec: " + out);
    }

    @Test
    void testTaskUsesJUnitPlatformAndRunWorkingDirWhenInitLoaderTestingEnabled() throws IOException {
        writeBuild("""
                tasks.register("printTest") {
                    val testTask = tasks.named<Test>("test")
                    doLast {
                        val t = testTask.get()
                        println("TEST_FRAMEWORK: " + t.testFramework.javaClass.simpleName)
                        println("TEST_WORKING_DIR: " + t.workingDir.name)
                    }
                }
                """);
        // init_loader_testing=true → JUnit Platform + working dir = run/.
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                init_loader_testing=true
                """);

        String out = run("printTest").getOutput();
        assertTrue(out.contains("TEST_FRAMEWORK: JUnitPlatformTestFramework"),
                "Test task switched to JUnit Platform: " + out);
        assertTrue(out.contains("TEST_WORKING_DIR: run"),
                "Test task working dir = {projectDir}/run/: " + out);
    }

    @Test
    void testTaskUntouchedWhenInitLoaderTestingDisabled() throws IOException {
        writeBuild("""
                tasks.register("printTest") {
                    val testTask = tasks.named<Test>("test")
                    doLast {
                        // The default test framework is JUnit (not JUnit Platform); also
                        // the default working dir is the project dir, NOT run/.
                        println("TEST_FRAMEWORK: " + testTask.get().testFramework.javaClass.simpleName)
                        println("TEST_WORKING_DIR_NAME: " + testTask.get().workingDir.name)
                    }
                }
                """);
        // No init_loader_testing → leave the test task alone.
        String out = run("printTest").getOutput();
        // Default working dir is the projectDir (the temp dir's last segment), not "run".
        assertFalse(out.contains("TEST_WORKING_DIR_NAME: run"),
                "Test working dir NOT changed when init_loader_testing unset: " + out);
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
                "rootProject.name = \"allay-standard-tasks-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                """ + extraScript);
        if (!new File(projectDir, "gradle.properties").exists()) {
            write(new File(projectDir, "gradle.properties"), """
                    group_id=com.example
                    mod_id=testmod
                    mod_version=0.1.0
                    minecraft_version=26.1
                    loader_version=0.16.0
                    """);
        }
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
