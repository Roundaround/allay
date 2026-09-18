package me.roundaround.allay.versions;

import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


/**
 * Unit tests for the version sentinel resolution system. Resolution is
 * cache-only — when no cache file exists for the targeted MC version,
 * the resolver must throw an actionable error directing the user to
 * run {@code :allayResolveVersions}.
 */
class VersionDefaultsTest {

    @TempDir
    File tempDir;

    @Test
    void isSentinelMatchesCaseInsensitivelyWithTrimming() {
        assertTrue(VersionDefaults.isSentinel("latest"));
        assertTrue(VersionDefaults.isSentinel("Latest"));
        assertTrue(VersionDefaults.isSentinel("LATEST"));
        assertTrue(VersionDefaults.isSentinel("  latest  "));

        assertFalse(VersionDefaults.isSentinel(null));
        assertFalse(VersionDefaults.isSentinel(""));
        assertFalse(VersionDefaults.isSentinel("0.18.5"));
        assertFalse(VersionDefaults.isSentinel("latest-snapshot"));
    }

    @Test
    void getReturnsNullWhenNoCacheExists() {
        Path cacheRoot = tempDir.toPath();
        assertNull(VersionDefaults.get("26.1", cacheRoot));
    }

    @Test
    void getReturnsPairingFromCache() throws Exception {
        Path cacheRoot = tempDir.toPath();
        VersionDefaults.VersionPairing pairing = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.19.0", "26.1.2.50-beta", "63.0.0"),
                "0.150.0+26.1", "19.0.0");
        VersionDefaultsCache.write(
                VersionDefaultsCache.resolve(cacheRoot, "26.1"),
                "26.1", pairing, Instant.now());

        VersionDefaults.VersionPairing result = VersionDefaults.get("26.1", cacheRoot);
        assertEquals("0.19.0", result.loaders().fabric());
        assertEquals("0.150.0+26.1", result.fabricApi());
    }

    @Test
    void resolveLoaderVersionReturnsCachedValues() throws Exception {
        Path cacheRoot = tempDir.toPath();
        VersionDefaults.VersionPairing pairing = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.19.0", "26.1.2.50-beta", "63.0.0"),
                null, null);
        VersionDefaultsCache.write(
                VersionDefaultsCache.resolve(cacheRoot, "26.1"),
                "26.1", pairing, Instant.now());

        assertEquals("0.19.0", VersionDefaults.resolveLoaderVersion("26.1", "fabric", cacheRoot));
        assertEquals("26.1.2.50-beta", VersionDefaults.resolveLoaderVersion("26.1", "neoforge", cacheRoot));
        assertEquals("63.0.0", VersionDefaults.resolveLoaderVersion("26.1", "forge", cacheRoot));
    }

    @Test
    void resolveLoaderVersionThrowsWhenNoCacheExists() {
        Path cacheRoot = tempDir.toPath();
        GradleException ex = assertThrows(GradleException.class,
                () -> VersionDefaults.resolveLoaderVersion("26.1", "fabric", cacheRoot));
        assertTrue(ex.getMessage().contains("loader_version=latest"));
        assertTrue(ex.getMessage().contains("allayResolveVersions"));
        assertTrue(ex.getMessage().contains("26.1"));
    }

    @Test
    void resolveLoaderVersionThrowsForUnknownLoaderName() throws Exception {
        Path cacheRoot = tempDir.toPath();
        VersionDefaults.VersionPairing pairing = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions("0.19.0", null, null),
                null, null);
        VersionDefaultsCache.write(
                VersionDefaultsCache.resolve(cacheRoot, "26.1"),
                "26.1", pairing, Instant.now());

        GradleException ex = assertThrows(GradleException.class,
                () -> VersionDefaults.resolveLoaderVersion("26.1", "bogus", cacheRoot));
        assertTrue(ex.getMessage().contains("loader=\"bogus\""));
        assertTrue(ex.getMessage().contains("fabric, neoforge, forge"));
    }

    @Test
    void resolveLoaderVersionThrowsWhenCachedFieldIsNull() throws Exception {
        Path cacheRoot = tempDir.toPath();
        VersionDefaults.VersionPairing pairing = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions(null, null, null),
                null, null);
        VersionDefaultsCache.write(
                VersionDefaultsCache.resolve(cacheRoot, "26.1"),
                "26.1", pairing, Instant.now());

        GradleException ex = assertThrows(GradleException.class,
                () -> VersionDefaults.resolveLoaderVersion("26.1", "fabric", cacheRoot));
        assertTrue(ex.getMessage().contains("allayResolveVersions"));
    }

    @Test
    void resolveFabricApiReturnsCachedValue() throws Exception {
        Path cacheRoot = tempDir.toPath();
        VersionDefaults.VersionPairing pairing = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions(null, null, null),
                "0.150.0+26.1", null);
        VersionDefaultsCache.write(
                VersionDefaultsCache.resolve(cacheRoot, "26.1"),
                "26.1", pairing, Instant.now());

        assertEquals("0.150.0+26.1", VersionDefaults.resolveFabricApi("26.1", cacheRoot));
    }

    @Test
    void resolveFabricApiThrowsWhenNoCacheExists() {
        Path cacheRoot = tempDir.toPath();
        GradleException ex = assertThrows(GradleException.class,
                () -> VersionDefaults.resolveFabricApi("99.99", cacheRoot));
        assertTrue(ex.getMessage().contains("fabric_version=latest"));
        assertTrue(ex.getMessage().contains("allayResolveVersions"));
    }

    @Test
    void resolveModMenuReturnsCachedValue() throws Exception {
        Path cacheRoot = tempDir.toPath();
        VersionDefaults.VersionPairing pairing = new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions(null, null, null),
                null, "19.0.0");
        VersionDefaultsCache.write(
                VersionDefaultsCache.resolve(cacheRoot, "26.1"),
                "26.1", pairing, Instant.now());

        assertEquals("19.0.0", VersionDefaults.resolveModMenu("26.1", cacheRoot));
    }

    @Test
    void resolveModMenuThrowsWhenNoCacheExists() {
        Path cacheRoot = tempDir.toPath();
        GradleException ex = assertThrows(GradleException.class,
                () -> VersionDefaults.resolveModMenu("99.99", cacheRoot));
        assertTrue(ex.getMessage().contains("mod_menu_version=latest"));
        assertTrue(ex.getMessage().contains("allayResolveVersions"));
    }

    @Test
    void resolveThrowsWhenMinecraftVersionIsNull() {
        assertThrows(GradleException.class,
                () -> VersionDefaults.resolveLoaderVersion(null, "fabric", tempDir.toPath()));
        assertThrows(GradleException.class,
                () -> VersionDefaults.resolveFabricApi(null, tempDir.toPath()));
        assertThrows(GradleException.class,
                () -> VersionDefaults.resolveModMenu(null, tempDir.toPath()));
    }

    private static String lockfileJson(String mc, String fabricLoader, String fabricApi, String modMenu) {
        return "{\"minecraftVersion\": \"" + mc + "\", \"fetchedAt\": \"2026-09-18T12:00:00Z\","
                + " \"loaders\": {\"fabric\": " + quoteOrNull(fabricLoader) + ", \"neoforge\": null, \"forge\": null},"
                + " \"fabricApi\": " + quoteOrNull(fabricApi) + ", \"modMenu\": " + quoteOrNull(modMenu) + "}";
    }

    private static String quoteOrNull(String v) {
        return v == null ? "null" : "\"" + v + "\"";
    }

    @Test
    void lockfileResolvesWithoutAnyUserCache() {
        Path emptyCacheRoot = tempDir.toPath();
        String lock = lockfileJson("26.1", "0.19.0", "0.150.0+26.1", "19.0.0");

        assertEquals("0.19.0", VersionDefaults.resolveLoaderVersion("26.1", "fabric", lock, emptyCacheRoot));
        assertEquals("0.150.0+26.1", VersionDefaults.resolveFabricApi("26.1", lock, emptyCacheRoot));
        assertEquals("19.0.0", VersionDefaults.resolveModMenu("26.1", lock, emptyCacheRoot));
    }

    @Test
    void lockfileWinsOverCachePerFieldAndCacheFillsItsGaps() {
        Path cacheRoot = tempDir.toPath();
        VersionDefaultsCache.write(VersionDefaultsCache.resolve(cacheRoot, "26.1"), "26.1",
                new VersionDefaults.VersionPairing(
                        new VersionDefaults.LoaderVersions("0.20.0", "26.1.2.50-beta", "63.0.0"),
                        "0.151.0+26.1", "19.1.0"),
                Instant.now());
        // Lockfile pins the Fabric loader but has no ModMenu value.
        String lock = lockfileJson("26.1", "0.19.0", null, null);

        assertEquals("0.19.0", VersionDefaults.resolveLoaderVersion("26.1", "fabric", lock, cacheRoot),
                "the committed lockfile wins over the per-user cache");
        assertEquals("26.1.2.50-beta", VersionDefaults.resolveLoaderVersion("26.1", "neoforge", lock, cacheRoot),
                "a field the lockfile lacks falls through to the cache");
        assertEquals("19.1.0", VersionDefaults.resolveModMenu("26.1", lock, cacheRoot));
    }

    @Test
    void lockfileForAnotherMinecraftVersionIsIgnored() {
        Path emptyCacheRoot = tempDir.toPath();
        String stale = lockfileJson("26.1", "0.19.0", "0.150.0+26.1", "19.0.0");

        assertNull(VersionDefaults.get("26.2", stale, emptyCacheRoot),
                "a lockfile written for a different minecraft_version must not leak across an MC bump");
        GradleException ex = assertThrows(GradleException.class,
                () -> VersionDefaults.resolveLoaderVersion("26.2", "fabric", stale, emptyCacheRoot));
        assertTrue(ex.getMessage().contains(VersionDefaultsCache.LOCKFILE_PATH),
                "the error names the lockfile as well as the cache: " + ex.getMessage());
    }

    @Test
    void malformedLockfileFallsThroughToCache() {
        Path cacheRoot = tempDir.toPath();
        VersionDefaultsCache.write(VersionDefaultsCache.resolve(cacheRoot, "26.1"), "26.1",
                new VersionDefaults.VersionPairing(
                        new VersionDefaults.LoaderVersions("0.20.0", null, null), null, null),
                Instant.now());

        assertEquals("0.20.0", VersionDefaults.resolveLoaderVersion("26.1", "fabric", "{not json", cacheRoot));
        assertNull(VersionDefaultsCache.parseSnapshotOrNull("   "));
    }
}
