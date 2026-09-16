package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression guards for the configuration-cache contract (Architectural
 * Commitment 2: "All work happens in tasks; configuration time only registers
 * them") + the default {@code org.gradle.configuration-cache=true}.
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
 *
 * <p><b>Isolation seeding.</b> Each test disables the Mojang download +
 * patch chain to stay hermetic, but {@code GameSourceAttachConfigurator}
 * Declares a synthetic {@code compileOnly} coordinate
 * ({@code allay.minecraft:patched-client-fabric:<mc>}) whose JAR is
 * normally produced by {@code patchGameJarForInjection}. CC fingerprints
 * {@code compileJava}'s {@code classpath} field at store time even when
 * {@code compileJava} is disabled, which forces that coordinate to
 * resolve. In a real build the JAR is provisioned first (the documented
 * "first cold build needs --no-configuration-cache" quirk; verified
 * green in a real provisioned consumer), so this is purely a test-
 * isolation gap: the disable-list no longer prevents the resolution.
 * {@link #seedPatchedGameArtifact} writes a stub JAR + POM into the
 * temp project's local game repo so the classpath resolves under CC,
 * keeping each test focused on the captured-{@code Project} violation it
 * actually guards.
 */
class ConfigurationCacheRegressionFunctionalTest {
    @TempDir
    File projectDir;

    /** Matches {@code minecraft_version} in each test's gradle.properties. */
    private static final String MC_VERSION = "26.1";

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

                // Prefix-matched, not a name list: the provisioning chain grows
                // per-loader tasks (mergeMinecraftJarsFabric, linemapGameJar*, ...)
                // and a hardcoded list silently stops covering them — which only
                // shows up on a machine whose shared game cache is cold.
                listOf("compileJava", "compileApiJava", "processResources",
                       "processAnnotations", "populateModResources",
                       "generateConstants", "generateBundleInfo").forEach { name ->
                    tasks.findByName(name)?.enabled = false
                }
                val provisioningPrefixes = listOf(
                    "fetch", "merge", "extract", "resolveGameLibraries",
                    "genGameSources", "genPatchedGameSources", "linemapGameJar",
                    "linkGameSources", "patchGameJar", "applyLoaderPatches",
                    "applyNeoFormPatches", "installProductionLoader", "parseLaunchProfile",
                    "parseServerArgs")
                tasks.configureEach {
                    if (provisioningPrefixes.any { name.startsWith(it) }) {
                        enabled = false
                    }
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=cc-jar-test
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
        seedPatchedGameArtifact();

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
        // assemble depends on jar + sourcesJar + shadowJar (when bundling).
        // Exercises the full standard-task wiring chain under CC.
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"cc-assemble-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                // Prefix-matched, not a name list: the provisioning chain grows
                // per-loader tasks (mergeMinecraftJarsFabric, linemapGameJar*, ...)
                // and a hardcoded list silently stops covering them — which only
                // shows up on a machine whose shared game cache is cold.
                listOf("compileJava", "compileApiJava", "processResources",
                       "processAnnotations", "populateModResources",
                       "generateConstants", "generateBundleInfo").forEach { name ->
                    tasks.findByName(name)?.enabled = false
                }
                val provisioningPrefixes = listOf(
                    "fetch", "merge", "extract", "resolveGameLibraries",
                    "genGameSources", "genPatchedGameSources", "linemapGameJar",
                    "linkGameSources", "patchGameJar", "applyLoaderPatches",
                    "applyNeoFormPatches", "installProductionLoader", "parseLaunchProfile",
                    "parseServerArgs")
                tasks.configureEach {
                    if (provisioningPrefixes.any { name.startsWith(it) }) {
                        enabled = false
                    }
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=cc-assemble-test
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
        seedPatchedGameArtifact();

        String first = run("assemble", "--configuration-cache", "--warning-mode=fail").getOutput();
        assertTrue(first.contains("BUILD SUCCESSFUL"),
                "First assemble run stores CC cleanly: " + first);

        String second = run("assemble", "--configuration-cache", "--warning-mode=fail").getOutput();
        assertTrue(second.contains("Reusing configuration cache"),
                "Second assemble run reuses CC: " + second);
    }

    @Test
    void libraryModeJarBuildsCleanlyUnderConfigurationCache() throws IOException {
        // libraryMode() flips multiple disable paths in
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
                    libraryMode()
                }

                // Prefix-matched, not a name list: the provisioning chain grows
                // per-loader tasks (mergeMinecraftJarsFabric, linemapGameJar*, ...)
                // and a hardcoded list silently stops covering them — which only
                // shows up on a machine whose shared game cache is cold.
                listOf("compileJava", "compileApiJava", "processResources",
                       "processAnnotations", "populateModResources",
                       "generateConstants", "generateBundleInfo").forEach { name ->
                    tasks.findByName(name)?.enabled = false
                }
                val provisioningPrefixes = listOf(
                    "fetch", "merge", "extract", "resolveGameLibraries",
                    "genGameSources", "genPatchedGameSources", "linemapGameJar",
                    "linkGameSources", "patchGameJar", "applyLoaderPatches",
                    "applyNeoFormPatches", "installProductionLoader", "parseLaunchProfile",
                    "parseServerArgs")
                tasks.configureEach {
                    if (provisioningPrefixes.any { name.startsWith(it) }) {
                        enabled = false
                    }
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=cc-lib-mode-test
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
        seedPatchedGameArtifact();

        String first = run("jar", "--configuration-cache", "--warning-mode=fail").getOutput();
        assertTrue(first.contains("BUILD SUCCESSFUL"),
                "First library-mode jar run stores CC cleanly: " + first);

        String second = run("jar", "--configuration-cache", "--warning-mode=fail").getOutput();
        assertTrue(second.contains("Reusing configuration cache"),
                "Second library-mode jar run reuses CC: " + second);
    }

    // Note: a bundling-mode shadowJar CC test isn't included here. Putting
    // any dep on the `libBundle` configuration makes
    // populateModResources's @InputFiles libraryBundleJars reference that
    // configuration, which CC fingerprints at store time — and
    // fingerprinting forces real artifact resolution. Without a real
    // artifact published to a real repo, the CC store fails on the
    // resolution error, NOT on a captured-Project violation. End-to-end
    // bundling-mode CC validation is the maintainer-script item in
    // scripts/maintainer-smoke.md (the deferred set), where a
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

    /**
     * Seeds a stub {@code allay.minecraft:patched-client-fabric:<mc>}
     * artifact (JAR + POM) into the temp project's local game repo at
     * {@code .gradle/allay/game/repo/...} so the synthetic
     * {@code compileOnly} coordinate declared by
     * {@code GameSourceAttachConfigurator} resolves when CC fingerprints
     * {@code compileJava}'s classpath. The JAR only needs to exist and be
     * a valid archive for CC's content-hash fingerprint — {@code compileJava}
     * is disabled, so its contents are never read for symbols. The POM
     * mirrors the (dependency-free) one the configurator writes at config
     * time. This replaces the JAR the (deliberately disabled)
     * provisioning chain would otherwise produce.
     */
    private void seedPatchedGameArtifact() throws IOException {
        File artifactDir = new File(projectDir,
                ".gradle/allay/game/repo/allay/minecraft/patched-client-fabric/" + MC_VERSION);
        Files.createDirectories(artifactDir.toPath());

        File jar = new File(artifactDir, "patched-client-fabric-" + MC_VERSION + ".jar");
        try (OutputStream out = Files.newOutputStream(jar.toPath());
             JarOutputStream jarOut = new JarOutputStream(out)) {
            // Empty-but-valid JAR: a single comment, no entries. Enough for
            // Gradle to fingerprint the artifact under configuration cache.
            jarOut.setComment("allay stub patched-client for CC isolation test");
        }

        File pom = new File(artifactDir, "patched-client-fabric-" + MC_VERSION + ".pom");
        Files.writeString(pom.toPath(), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd"
                         xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>allay.minecraft</groupId>
                  <artifactId>patched-client-fabric</artifactId>
                  <version>%s</version>
                </project>
                """.formatted(MC_VERSION), StandardCharsets.UTF_8);
    }
}
