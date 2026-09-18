package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A clean checkout with {@code latest} sentinels must configure from the
 * committed {@code gradle/allay-versions.json} alone. TestKit's isolated
 * Gradle user home has no per-user version cache, which is exactly the
 * fresh-runner situation that broke Trove's CI.
 */
class VersionLockfileFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void lockfileAloneConfiguresLatestSentinelsAndIsAConfigurationCacheInput() throws IOException {
        writeProject();
        File lockfile = new File(projectDir, "gradle/allay-versions.json");
        lockfile.getParentFile().mkdirs();
        Files.writeString(lockfile.toPath(), lockfile("0.16.0"));

        BuildResult first = run("help", "--configuration-cache");
        assertFalse(first.getOutput().contains("version-resolve-only"),
                "no degraded mode when the lockfile covers the MC version: " + first.getOutput());
        assertTrue(first.getOutput().contains("Configuration cache entry stored"), first.getOutput());

        // A pulled-in lockfile change must invalidate the entry, not be served stale.
        Files.writeString(lockfile.toPath(), lockfile("0.16.1"));
        BuildResult second = run("help", "--configuration-cache");
        assertFalse(second.getOutput().contains("Reusing configuration cache"),
                "the lockfile read is a configuration-cache input: " + second.getOutput());
    }

    @Test
    void withoutLockfileOrCacheTheProjectDegradesAndNamesTheLockfile() throws IOException {
        writeProject();
        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments("help")
                .withProjectDir(projectDir)
                .buildAndFail();
        assertTrue(result.getOutput().contains("version-resolve-only"), result.getOutput());
        assertTrue(result.getOutput().contains("gradle/allay-versions.json"),
                "the degraded-mode message tells the user to commit the lockfile: " + result.getOutput());
    }

    private static String lockfile(String fabricLoader) {
        return """
                {"minecraftVersion": "26.1", "fetchedAt": "2026-09-18T12:00:00Z",
                 "loaders": {"fabric": "%s", "neoforge": null, "forge": null},
                 "fabricApi": null, "modMenu": null}
                """.formatted(fabricLoader);
    }

    private void writeProject() throws IOException {
        Files.writeString(new File(projectDir, "settings.gradle.kts").toPath(),
                "rootProject.name = \"allay-lockfile-test\"\n");
        Files.writeString(new File(projectDir, "build.gradle.kts").toPath(), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);
        Files.writeString(new File(projectDir, "gradle.properties").toPath(), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=latest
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
}
