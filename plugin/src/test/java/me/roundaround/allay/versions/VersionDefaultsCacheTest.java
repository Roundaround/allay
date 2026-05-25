package me.roundaround.allay.versions;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for the per-user version cache reader/writer.
 */
class VersionDefaultsCacheTest {

    @TempDir
    File tempDir;

    @Test
    void resolveLaysOutTheCachePathUnderTheCacheRoot() {
        Path cacheRoot = tempDir.toPath();
        Path file = VersionDefaultsCache.resolve(cacheRoot, "26.1");
        assertEquals(cacheRoot.resolve("versions").resolve("26.1.json"), file);
    }

    @Test
    void readOrNullReturnsNullForMissingFile() {
        Path missing = tempDir.toPath().resolve("does-not-exist.json");
        assertNull(VersionDefaultsCache.readOrNull(missing));
    }

    @Test
    void readOrNullReturnsNullForMalformedJson() throws Exception {
        Path file = tempDir.toPath().resolve("bad.json");
        Files.writeString(file, "this is not json {", StandardCharsets.UTF_8);
        assertNull(VersionDefaultsCache.readOrNull(file));
    }

    @Test
    void writeThenReadRoundTripsAllFields() {
        Path file = VersionDefaultsCache.resolve(tempDir.toPath(), "26.1");
        VersionDefaults.VersionPairing original = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.19.0", "26.1.3.42-beta", "63.0.0"),
                "0.150.0+26.1.3",
                "18.0.0");

        VersionDefaultsCache.write(file, "26.1", original, Instant.parse("2026-05-17T19:42:31Z"));
        assertTrue(Files.isRegularFile(file));

        VersionDefaults.VersionPairing read = VersionDefaultsCache.readOrNull(file);
        assertEquals(original, read);
    }

    @Test
    void writePersistsNullFieldsAsExplicitJsonNull() throws Exception {
        Path file = VersionDefaultsCache.resolve(tempDir.toPath(), "26.1");
        VersionDefaults.VersionPairing pairing = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.19.0", "26.1.3.42-beta", null),
                "0.150.0+26.1.3",
                null);
        VersionDefaultsCache.write(file, "26.1", pairing, Instant.now());

        String json = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"forge\": null"), "forge serialized as JSON null: " + json);
        assertTrue(json.contains("\"modMenu\": null"), "modMenu serialized as JSON null: " + json);
    }

    @Test
    void resolverReadsFromCache() throws Exception {
        Path cacheRoot = tempDir.toPath();
        Path file = VersionDefaultsCache.resolve(cacheRoot, "26.1");
        VersionDefaults.VersionPairing pairing = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.99.0-cache", "26.1.2.50", "63.0.0"),
                "0.150.0+26.1", "19.0.0");
        VersionDefaultsCache.write(file, "26.1", pairing, Instant.now());

        assertEquals("0.99.0-cache",
                VersionDefaults.resolveLoaderVersion("26.1", "fabric", cacheRoot));
        assertEquals("0.150.0+26.1",
                VersionDefaults.resolveFabricApi("26.1", cacheRoot));
        assertEquals("19.0.0",
                VersionDefaults.resolveModMenu("26.1", cacheRoot));
    }

    @Test
    void resolverThrowsWhenNoCacheFileExists() {
        Path cacheRoot = tempDir.toPath();
        org.gradle.api.GradleException ex = org.junit.jupiter.api.Assertions.assertThrows(
                org.gradle.api.GradleException.class,
                () -> VersionDefaults.resolveLoaderVersion("99.99", "fabric", cacheRoot));
        assertTrue(ex.getMessage().contains("allayResolveVersions"));
        assertTrue(ex.getMessage().contains("99.99"));
    }
}
