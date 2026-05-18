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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC §6 cleanup tasks. Verifies:
 *  - both new tasks register under the Allay group;
 *  - cleanAllayCache wipes {projectDir}/.gradle/allay/;
 *  - deleteCachedPlugin's delete-target list always includes Allay's own
 *    artifact dir, and additionally the active library's group dir when
 *    a library is opted in.
 */
class CleanupConfiguratorFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void bothCleanupTasksRegisteredUnderAllayGroup() throws IOException {
        writeBuild("");
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("cleanAllayCache"),
                "cleanAllayCache registered: " + out);
        assertTrue(out.contains("deleteCachedPlugin"),
                "deleteCachedPlugin registered: " + out);
    }

    @Test
    void cleanAllayCacheWipesProjectCacheDir() throws IOException {
        writeBuild("");
        // Pre-seed the per-project cache so the task has something to delete.
        File cacheDir = new File(projectDir, ".gradle/allay/release");
        cacheDir.mkdirs();
        File seedFile = new File(cacheDir, "published-versions.json");
        Files.writeString(seedFile.toPath(), "{}");
        assertTrue(seedFile.exists(), "Pre-seeded cache file: " + seedFile);

        run("cleanAllayCache");
        assertFalse(seedFile.exists(),
                "Cache file removed after cleanAllayCache: " + seedFile);
        assertFalse(new File(projectDir, ".gradle/allay").exists(),
                "Whole .gradle/allay/ dir removed");
    }

    @Test
    void deleteCachedPluginTargetsIncludeAllayCoordsByDefault() throws IOException {
        writeBuild("""
                tasks.register("printTargets") {
                    val task = tasks.named<Delete>("deleteCachedPlugin")
                    val targets = task.get().delete.flatMap { d ->
                        when (d) {
                            is org.gradle.api.provider.Provider<*> -> {
                                val v = d.orNull
                                when (v) {
                                    is List<*> -> v
                                    null -> emptyList<Any>()
                                    else -> listOf(v)
                                }
                            }
                            is List<*> -> d
                            else -> listOf(d)
                        }
                    }.map { it.toString() }
                    doLast { targets.forEach { println("TARGET: " + it) } }
                }
                """);

        // File.toString() uses the platform separator (\ on Windows), so
        // normalize before matching the group/artifact joiner.
        String out = run("printTargets").getOutput().replace('\\', '/');
        // Allay's own coords always present.
        assertTrue(out.contains("me.roundaround/allay"),
                "Allay's own group/artifact dir in delete targets: " + out);
        // No library opted in → no library group dir.
        // (Hard to assert absence without false positives — just confirm presence
        // of the always-on entry.)
    }

    @Test
    void deleteCachedPluginTargetsIncludeEveryLibraryGroupWithDeclaredDeps() throws IOException {
        writeBuild("""
                dependencies {
                    // Two libraries from different groups — both group dirs
                    // should appear in the deletion target list.
                    "libBundle"("me.example.somelibgroup:somelib:1.0.0")
                    "libBundle"("com.other.publisher:otherlib:2.0.0")
                }
                tasks.register("printTargets") {
                    val task = tasks.named<Delete>("deleteCachedPlugin")
                    val targets = task.get().delete.flatMap { d ->
                        when (d) {
                            is org.gradle.api.provider.Provider<*> -> {
                                val v = d.orNull
                                when (v) {
                                    is List<*> -> v
                                    null -> emptyList<Any>()
                                    else -> listOf(v)
                                }
                            }
                            is List<*> -> d
                            else -> listOf(d)
                        }
                    }.map { it.toString() }
                    doLast { targets.forEach { println("TARGET: " + it) } }
                }
                """);

        String out = run("printTargets").getOutput();
        assertTrue(out.contains("me.example.somelibgroup"),
                "First library group dir included: " + out);
        assertTrue(out.contains("com.other.publisher"),
                "Second library group dir included: " + out);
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
        writeBuild(extraScript, "");
    }

    private void writeBuild(String extraScript, String extraProps) throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-cleanup-test\"\n");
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
                """ + extraProps);
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
