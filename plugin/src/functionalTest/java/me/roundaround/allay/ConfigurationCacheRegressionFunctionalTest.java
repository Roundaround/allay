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
 * Regression guards for the configuration-cache contract in SPEC's
 * Architectural Commitment 2 ("All work happens in tasks; configuration
 * time only registers them") + the §3.2 default
 * {@code org.gradle.configuration-cache=true}.
 *
 * <p>Configuration cache rejects any task that captures a
 * {@code DefaultProject} reference (or anything reachable from it) in a
 * stored field — typically via {@code task.from(..., spec -> project.x)}
 * or {@code task.doLast(action -> project.y)} patterns. Hoisting the
 * captured value into a {@code Provider<T>} or a primitive
 * {@code String}/{@code File} pulled OUT of the lambda preserves the
 * lazy-evaluation goal without dragging the project reference along.
 *
 * <p>The tests below pin the three scenarios the
 * JAR_TASK_CC_VIOLATION issue file called out:
 * single-jar build, full assemble (chains in everything {@code assemble}
 * depends on), and library mode (different task wiring path).
 */
class ConfigurationCacheRegressionFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void jarTaskBuildsCleanlyUnderConfigurationCache() throws IOException {
        // Bypass compileJava + the Mojang download chain so the test stays
        // hermetic — the CC violation we're guarding against is a config-time
        // capture in the jar task, not anything tied to its actual content.
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"cc-jar-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                listOf("compileJava", "compileApiJava", "processResources",
                       "processAnnotations", "populateModResources",
                       "fetchVersionManifest", "fetchVersionMetadata",
                       "fetchGameJars", "fetchAssetIndex", "fetchAssets",
                       "extractNatives", "resolveGameLibraries",
                       "generateConstants", "generateBundleInfo").forEach { name ->
                    tasks.findByName(name)?.enabled = false
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=cc-jar-test
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        // First run: CC store. With the JAR_TASK_CC_VIOLATION fix, this stores cleanly
        // (without the fix, "cannot serialize DefaultProject" makes this fail).
        String first = run("jar", "--configuration-cache", "--warning-mode=fail").getOutput();
        assertTrue(first.contains("Calculating task graph"),
                "First run computes the graph: " + first);
        assertTrue(first.contains("BUILD SUCCESSFUL"),
                "First run stores CC cleanly: " + first);

        // Second run: CC reuse confirms the stored entry is valid.
        String second = run("jar", "--configuration-cache", "--warning-mode=fail").getOutput();
        assertTrue(second.contains("Reusing configuration cache"),
                "Second run reuses CC: " + second);
    }

    @Test
    void assembleTaskBuildsCleanlyUnderConfigurationCache() throws IOException {
        // assemble depends on jar + sourcesJar + variantJars (when variants
        // declared) + shadowJar (when bundling). Exercises the full standard-
        // task wiring chain under CC.
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"cc-assemble-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                allay {
                    variants {
                        create("ALPHA")
                    }
                }

                listOf("compileJava", "compileApiJava", "processResources",
                       "processAnnotations", "populateModResources",
                       "fetchVersionManifest", "fetchVersionMetadata",
                       "fetchGameJars", "fetchAssetIndex", "fetchAssets",
                       "extractNatives", "resolveGameLibraries",
                       "generateConstants", "generateBundleInfo",
                       "variantJars").forEach { name ->
                    tasks.findByName(name)?.enabled = false
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=cc-assemble-test
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        String first = run("assemble", "--configuration-cache", "--warning-mode=fail").getOutput();
        assertTrue(first.contains("BUILD SUCCESSFUL"),
                "First assemble run stores CC cleanly: " + first);

        String second = run("assemble", "--configuration-cache", "--warning-mode=fail").getOutput();
        assertTrue(second.contains("Reusing configuration cache"),
                "Second assemble run reuses CC: " + second);
    }

    @Test
    void libraryModeJarBuildsCleanlyUnderConfigurationCache() throws IOException {
        // configureForLibrary() flips multiple disable paths in
        // LibraryBundleConfigurator (jar STAYS enabled; shadowJar / generate*
        // tasks disabled). Exercises that the library-mode branch doesn't
        // capture project either.
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"cc-lib-mode-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                allay {
                    configureForLibrary()
                }

                listOf("compileJava", "compileApiJava", "processResources",
                       "processAnnotations", "populateModResources",
                       "fetchVersionManifest", "fetchVersionMetadata",
                       "fetchGameJars", "fetchAssetIndex", "fetchAssets",
                       "extractNatives", "resolveGameLibraries",
                       "generateConstants", "generateBundleInfo").forEach { name ->
                    tasks.findByName(name)?.enabled = false
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=cc-lib-mode-test
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        String first = run("jar", "--configuration-cache", "--warning-mode=fail").getOutput();
        assertTrue(first.contains("BUILD SUCCESSFUL"),
                "First library-mode jar run stores CC cleanly: " + first);

        String second = run("jar", "--configuration-cache", "--warning-mode=fail").getOutput();
        assertTrue(second.contains("Reusing configuration cache"),
                "Second library-mode jar run reuses CC: " + second);
    }

    // Note: a bundling-mode shadowJar CC test isn't included here. Opting
    // into a library (allay.library { coordinates/version/modules }) makes
    // populateModResources's @InputFiles libraryBundleJars reference the
    // {libId}Bundle configuration, which CC fingerprints at store time —
    // and fingerprinting forces real artifact resolution. Without a real
    // artifact published to a real repo, the CC store fails on the
    // resolution error, NOT on a captured-Project violation. End-to-end
    // bundling-mode CC validation is the maintainer-script item in
    // scripts/maintainer-smoke.md (the Phase 18 deferred set), where a
    // real library artifact is available.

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
