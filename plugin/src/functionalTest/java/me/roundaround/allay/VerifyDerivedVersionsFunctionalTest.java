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
 * Covers {@code allayVerifyDerivedVersions}' wiring. The assertion logic
 * itself is unit-tested in {@code DerivedVersionVerifierTest}; what's
 * exercised here is that the task reaches that logic with the right
 * inputs, fails the build on a mismatch, and stays out of the way in
 * library mode.
 *
 * <p>Both the pack-version sidecar and the emitted-resources directory
 * are supplied as fixtures so these runs need no Mojang download.
 */
class VerifyDerivedVersionsFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void registeredUnderTheAllaySetupGroup() throws IOException {
        writeProject("26.2", 88, "26.2.*");
        String out = run("tasks", "--all").getOutput();
        assertTrue(out.contains("allayVerifyDerivedVersions"),
                "verify task registered: " + out);
    }

    @Test
    void passesAndWritesAReportWhenTheEmittedValuesMatch() throws IOException {
        writeProject("26.2", 88, "26.2.*");

        BuildResult result = run("allayVerifyDerivedVersions");

        assertTrue(result.getOutput().contains("PASS pack-format"), result.getOutput());
        File report = new File(projectDir, "build/allay/verify/derived-versions.txt");
        assertTrue(report.exists(), "report written at " + report);
        assertTrue(Files.readString(report.toPath()).contains("minecraft_version : 26.2"));
    }

    @Test
    void failsTheBuildWhenThePackFormatIsPinnedToAnotherMinecraftVersion() throws IOException {
        // 26.2's client jar declares resource_major 88; emitting 84 is the
        // shape of the bug that shipped on main.
        writeProject("26.2", 84, "26.2.*");

        BuildResult result = runAndFail("allayVerifyDerivedVersions");

        assertTrue(result.getOutput().contains("pack-format"), result.getOutput());
        assertTrue(result.getOutput().contains("emitted:  84"), result.getOutput());
        assertTrue(result.getOutput().contains("expected: 88"), result.getOutput());
    }

    @Test
    void failsTheBuildOnAnUnboundedMinecraftDependency() throws IOException {
        writeProject("26.2", 88, ">=26.2");

        BuildResult result = runAndFail("allayVerifyDerivedVersions");

        assertTrue(result.getOutput().contains("minecraft-dependency"), result.getOutput());
        assertTrue(result.getOutput().contains("also admits Minecraft 26.3"), result.getOutput());
    }

    @Test
    void disabledInLibraryMode() throws IOException {
        writeProject("26.2", 88, "26.2.*", "allay { libraryMode() }");

        BuildResult result = run("allayVerifyDerivedVersions");

        assertTrue(result.getOutput().contains("SKIPPED")
                        || result.getOutput().contains("BUILD SUCCESSFUL"),
                result.getOutput());
        assertFalse(new File(projectDir, "build/allay/verify/derived-versions.txt").exists(),
                "a disabled task writes no report");
    }

    private void writeProject(String minecraftVersion, int packFormat, String minecraftDependency)
            throws IOException {
        writeProject(minecraftVersion, packFormat, minecraftDependency, "");
    }

    private void writeProject(
            String minecraftVersion, int packFormat, String minecraftDependency, String extraDsl)
            throws IOException {
        // Stand-in for extractPackVersion's sidecar: 26.2's real numbers.
        write(new File(projectDir, "fixtures/pack-version.json"),
                "{\"resourceMajor\":88,\"resourceMinor\":0,\"dataMajor\":107,\"dataMinor\":0}");

        // Stand-in for populateModResources' output.
        File emitted = new File(projectDir, "fixtures/emitted");
        emitted.mkdirs();
        write(new File(emitted, "pack.mcmeta"), String.format(
                "{\"pack\": {\"description\": \"d\", \"pack_format\": %d,"
                        + " \"min_format\": [%d, 0], \"max_format\": [%d, 0]}}",
                packFormat, packFormat, packFormat));
        write(new File(emitted, "fabric.mod.json"), String.format(
                "{\"schemaVersion\": 1, \"id\": \"testmod\","
                        + " \"depends\": {\"minecraft\": \"%s\"}}",
                minecraftDependency));

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-verify-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.verify.VerifyDerivedVersionsTask

                plugins {
                    id("me.roundaround.allay")
                }

                %s

                tasks.named<VerifyDerivedVersionsTask>("allayVerifyDerivedVersions") {
                    setDependsOn(emptySet<Any>())
                    packVersionFile.set(file("fixtures/pack-version.json"))
                    emittedResourcesDir.set(file("fixtures/emitted"))
                }
                """.formatted(extraDsl));
        write(new File(projectDir, "gradle.properties"), String.join("\n",
                "group_id=com.example",
                "mod_id=testmod",
                "mod_version=0.1.0",
                "minecraft_version=" + minecraftVersion,
                "loader_version=0.16.0"));
    }

    private BuildResult run(String... args) {
        return runner(args).build();
    }

    private BuildResult runAndFail(String... args) {
        return runner(args).buildAndFail();
    }

    private GradleRunner runner(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withProjectDir(projectDir)
                .withArguments(args);
    }

    private static void write(File file, String content) throws IOException {
        file.getParentFile().mkdirs();
        Files.writeString(file.toPath(), content);
    }
}
