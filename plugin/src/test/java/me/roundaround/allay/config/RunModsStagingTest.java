package me.roundaround.allay.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;

/**
 * Unit coverage for {@link RunModsStaging} — the AL-051 run/mods staging that
 * deletes a prior version's jar before copying in the freshly built one, so a
 * mod-version bump (the version is part of the archive filename) doesn't leave
 * two copies in {@code run/mods/} for the loader to boot as duplicates.
 *
 * <p>The crux is {@link RunModsStaging#staleVersionedSiblings}: the consumer jar
 * ({@code mymod-<ver>.jar}, no classifier) and the game-test jar
 * ({@code mymod-<ver>-gametest.jar}) share a base name and live in the same dir,
 * so each must prune only its own prior versions and never the other.
 */
class RunModsStagingTest {

    private static List<String> consumerStale(List<String> existing, String currentName, String version) {
        return RunModsStaging.staleVersionedSiblings(existing, currentName, version, "", "jar");
    }

    private static List<String> gametestStale(List<String> existing, String currentName, String version) {
        return RunModsStaging.staleVersionedSiblings(existing, currentName, version, "gametest", "jar");
    }

    @Test
    void consumerBumpPrunesPriorVersion() {
        List<String> existing = List.of("mymod-1.0.0.jar", "mymod-1.0.1.jar");
        assertIterableEquals(List.of("mymod-1.0.0.jar"),
                consumerStale(existing, "mymod-1.0.1.jar", "1.0.1"));
    }

    @Test
    void consumerKeepsTheJarBeingStaged() {
        // The current jar is never its own stale sibling.
        assertTrue(consumerStale(List.of("mymod-1.0.1.jar"), "mymod-1.0.1.jar", "1.0.1").isEmpty());
    }

    @Test
    void consumerCleanupNeverTouchesGametestSibling() {
        // The single most important case: cleaning the no-classifier consumer jar
        // must leave the -gametest jar (same base name, same dir) alone.
        List<String> existing = List.of(
                "mymod-1.0.0.jar", "mymod-1.0.0-gametest.jar", "mymod-1.0.1-gametest.jar");
        assertIterableEquals(List.of("mymod-1.0.0.jar"),
                consumerStale(existing, "mymod-1.0.1.jar", "1.0.1"));
    }

    @Test
    void gametestBumpPrunesPriorGametestVersionOnly() {
        List<String> existing = List.of(
                "mymod-1.0.0-gametest.jar", "mymod-1.0.1-gametest.jar",
                "mymod-1.0.0.jar", "mymod-1.0.1.jar");
        assertIterableEquals(List.of("mymod-1.0.0-gametest.jar"),
                gametestStale(existing, "mymod-1.0.1-gametest.jar", "1.0.1"));
    }

    @Test
    void prunesMultiplePriorVersions() {
        List<String> existing = List.of("mymod-0.9.0.jar", "mymod-1.0.0.jar", "mymod-1.0.1.jar");
        List<String> stale = consumerStale(existing, "mymod-1.0.1.jar", "1.0.1");
        assertEquals(2, stale.size());
        assertTrue(stale.contains("mymod-0.9.0.jar"));
        assertTrue(stale.contains("mymod-1.0.0.jar"));
    }

    @Test
    void plusSuffixedVersionsArePrunable() {
        // Workspace mods use `+`-tagged versions (e.g. 5.0.0+mc26.1); the '+' is
        // not a classifier separator, so prior versions still prune.
        List<String> existing = List.of("mymod-5.0.0+mc26.1.jar");
        assertIterableEquals(List.of("mymod-5.0.0+mc26.1.jar"),
                consumerStale(existing, "mymod-5.1.0+mc26.1.jar", "5.1.0+mc26.1"));
    }

    @Test
    void hyphenatedVersionDegradesToNoCleanupNotWrongDeletion() {
        // A '-' in the version (e.g. 1.0.0-SNAPSHOT) is indistinguishable from a
        // classifier separator by filename alone, so the no-classifier consumer
        // cleanup conservatively skips — the old jar lingers (the pre-fix
        // behavior) rather than risk deleting a differently-classified sibling.
        List<String> existing = List.of("mymod-1.0.0-SNAPSHOT.jar");
        assertTrue(consumerStale(existing, "mymod-1.0.1-SNAPSHOT.jar", "1.0.1-SNAPSHOT").isEmpty());
    }

    @Test
    void unrelatedModWithSharedPrefixIsLeftAlone() {
        // A different mod that happens to extend the base ("mymod-extra") parses
        // to a hyphenated middle and is skipped — only this project's own
        // single-base-name artifact is ever pruned.
        List<String> existing = List.of("mymod-extra-1.0.0.jar");
        assertTrue(consumerStale(existing, "mymod-1.0.1.jar", "1.0.1").isEmpty());
    }

    @Test
    void emptyOrUnspecifiedVersionSkipsCleanup() {
        // Without a version segment we can't identify prior versions; stage as-is.
        assertTrue(consumerStale(List.of("mymod.jar"), "mymod.jar", "").isEmpty());
    }

    @Test
    void unexpectedNameShapeSkipsCleanup() {
        // currentName must end with the derived classifier suffix; if it doesn't,
        // bail rather than guess.
        assertTrue(
                RunModsStaging.staleVersionedSiblings(
                        List.of("whatever.zip"), "mymod-1.0.0.jar", "1.0.0", "", "jar")
                        .isEmpty());
    }

    @Test
    void stageDeletesPriorVersionAndCopiesNew(@TempDir Path tmp) throws IOException {
        File modsDir = tmp.resolve("run/mods").toFile();
        assertTrue(modsDir.mkdirs());
        // Pre-existing stale jar from a prior version + a sibling gametest jar.
        Files.writeString(new File(modsDir, "mymod-1.0.0.jar").toPath(), "old");
        Files.writeString(new File(modsDir, "mymod-1.0.0-gametest.jar").toPath(), "gametest");

        File built = tmp.resolve("mymod-1.0.1.jar").toFile();
        Files.writeString(built.toPath(), "new");

        RunModsStaging.stage(modsDir, built, "1.0.1", "", "jar",
                org.gradle.api.logging.Logging.getLogger(RunModsStagingTest.class));

        assertFalse(new File(modsDir, "mymod-1.0.0.jar").exists(), "stale prior version should be removed");
        assertTrue(new File(modsDir, "mymod-1.0.1.jar").exists(), "new version should be staged");
        assertTrue(new File(modsDir, "mymod-1.0.0-gametest.jar").exists(),
                "the gametest sibling must survive the consumer cleanup");
        assertEquals("new", Files.readString(new File(modsDir, "mymod-1.0.1.jar").toPath()));
    }

    @Test
    void stageCreatesModsDirWhenAbsent(@TempDir Path tmp) throws IOException {
        File modsDir = tmp.resolve("run/mods").toFile();
        File built = tmp.resolve("mymod-1.0.0.jar").toFile();
        Files.writeString(built.toPath(), "fresh");

        RunModsStaging.stage(modsDir, built, "1.0.0", "", "jar",
                org.gradle.api.logging.Logging.getLogger(RunModsStagingTest.class));

        assertTrue(new File(modsDir, "mymod-1.0.0.jar").exists());
    }
}
