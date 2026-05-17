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
 * Unit tests for the AL-010 half 2 cache reader/writer and the
 * per-field merge with the static table.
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
        assertNull(VersionDefaultsCache.readOrNull(file),
                "Corrupted cache should fall through to the static table, not throw.");
    }

    @Test
    void writeThenReadRoundTripsAllFields() {
        Path file = VersionDefaultsCache.resolve(tempDir.toPath(), "26.1");
        VersionDefaults.VersionPairing original = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.19.0", "26.1.3.42-beta", "63.0.0", null),
                "0.150.0+26.1.3",
                "18.0.0");

        VersionDefaultsCache.write(file, "26.1", original, Instant.parse("2026-05-17T19:42:31Z"));
        assertTrue(Files.isRegularFile(file), "Write created the file at " + file);

        VersionDefaults.VersionPairing read = VersionDefaultsCache.readOrNull(file);
        assertEquals(original, read);
    }

    @Test
    void writePersistsNullFieldsAsExplicitJsonNull() throws Exception {
        // Forge omitted (null) — the JSON must still carry an explicit
        // null for that key, so the resolver's merge can tell "we tried
        // and the source produced nothing" apart from "no cache file at
        // all". Distinguishes the per-field-fallback case from the
        // whole-pairing-fallback case.
        Path file = VersionDefaultsCache.resolve(tempDir.toPath(), "26.1");
        VersionDefaults.VersionPairing pairing = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.19.0", "26.1.3.42-beta", null, null),
                "0.150.0+26.1.3",
                null);
        VersionDefaultsCache.write(file, "26.1", pairing, Instant.now());

        String json = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"forge\": null"), "forge serialized as JSON null: " + json);
        assertTrue(json.contains("\"modMenu\": null"), "modMenu serialized as JSON null: " + json);
    }

    @Test
    void mergeCacheNullReturnsBaseUnchanged() {
        VersionDefaults.VersionPairing base = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.18.5", "26.1.2.41-beta", "62.0.9", null),
                "0.148.0+26.1.2", "18.0.0-alpha.8");
        assertEquals(base, VersionDefaultsCache.merge(base, null));
    }

    @Test
    void mergeBaseNullReturnsCacheUnchanged() {
        VersionDefaults.VersionPairing cache = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.19.0", null, null, null),
                "0.149.0+26.1.3", null);
        assertEquals(cache, VersionDefaultsCache.merge(null, cache));
    }

    @Test
    void mergePreferCacheValuesPerFieldWithStaticTableFallback() {
        VersionDefaults.VersionPairing base = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.18.5", "26.1.2.41-beta", "62.0.9", null),
                "0.148.0+26.1.2", "18.0.0-alpha.8");
        VersionDefaults.VersionPairing cache = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.19.0", null, "63.1.0", "0.30.0"),
                null, "19.0.0");

        VersionDefaults.VersionPairing merged = VersionDefaultsCache.merge(base, cache);

        // Per-field: cache wins when non-null, base wins when cache is null.
        assertEquals("0.19.0", merged.loaders().fabric(),       "cache wins per-field (fabric)");
        assertEquals("26.1.2.41-beta", merged.loaders().neoforge(), "cache null → base value (neoforge)");
        assertEquals("63.1.0", merged.loaders().forge(),       "cache wins per-field (forge)");
        assertEquals("0.30.0", merged.loaders().quilt(),       "cache adds where base was null (quilt)");
        assertEquals("0.148.0+26.1.2", merged.fabricApi(),     "cache null → base value (fabricApi)");
        assertEquals("19.0.0", merged.modMenu(),               "cache wins per-field (modMenu)");
    }

    @Test
    void resolveLoaderVersionConsultsCacheBeforeStaticTable() throws Exception {
        // The cache value should override the static table even when
        // both are present — same MC version, cache wins.
        Path cacheRoot = tempDir.toPath();
        Path file = VersionDefaultsCache.resolve(cacheRoot, "26.1");
        VersionDefaults.VersionPairing override = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.99.0-cache", null, null, null),
                null, null);
        VersionDefaultsCache.write(file, "26.1", override, Instant.now());

        // No-cache call: static table value.
        assertEquals("0.18.5", VersionDefaults.resolveLoaderVersion("26.1", "fabric", null));
        // With cache: cache value wins on the fabric column.
        assertEquals("0.99.0-cache",
                VersionDefaults.resolveLoaderVersion("26.1", "fabric", cacheRoot));
        // Cache leaves neoforge null → falls through to static table.
        assertEquals("26.1.2.41-beta",
                VersionDefaults.resolveLoaderVersion("26.1", "neoforge", cacheRoot));
    }

    @Test
    void cacheCanAddMinecraftVersionsTheStaticTableDoesntKnow() throws Exception {
        Path cacheRoot = tempDir.toPath();
        Path file = VersionDefaultsCache.resolve(cacheRoot, "26.2");
        VersionDefaults.VersionPairing future = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.20.0", null, null, null),
                "0.160.0+26.2", null);
        VersionDefaultsCache.write(file, "26.2", future, Instant.now());

        // 26.2 isn't in the static table — without a cache, this would
        // throw "no row for this version." With the cache file in place,
        // the merge logic returns the cache value alone.
        assertEquals("0.20.0", VersionDefaults.resolveLoaderVersion("26.2", "fabric", cacheRoot));
        assertEquals("0.160.0+26.2", VersionDefaults.resolveFabricApi("26.2", cacheRoot));
    }

    @Test
    void resolverErrorPointsAtAllayResolveVersionsTaskWhenBothCacheAndTableMiss() {
        Path cacheRoot = tempDir.toPath();
        // No cache file exists for 99.99 either — the error message
        // must mention :allayResolveVersions as the refresh path so the
        // user knows how to populate it.
        org.gradle.api.GradleException ex = org.junit.jupiter.api.Assertions.assertThrows(
                org.gradle.api.GradleException.class,
                () -> VersionDefaults.resolveLoaderVersion("99.99", "fabric", cacheRoot));
        assertTrue(ex.getMessage().contains(":allayResolveVersions"),
                "error should point at the refresh task: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("99.99"),
                "error should echo the offending MC: " + ex.getMessage());
    }
}
