package me.roundaround.allay.game;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GameCachePathsTest {

    private final GameCachePaths paths = GameCachePaths.under(Path.of("/cache"));

    @Test
    void manifestPaths() {
        assertEquals(Path.of("/cache/version_manifest_v2.json"), paths.versionManifest());
        assertEquals(Path.of("/cache/version_manifest_v2.json.etag"), paths.versionManifestEtag());
    }

    @Test
    void perVersionPaths() {
        assertEquals(Path.of("/cache/versions/26.1/version.json"), paths.versionMetadata("26.1"));
        assertEquals(Path.of("/cache/versions/26.1/client.jar"), paths.clientJar("26.1"));
        assertEquals(Path.of("/cache/versions/26.1/server.jar"), paths.serverJar("26.1"));
    }

    @Test
    void assetPaths() {
        assertEquals(Path.of("/cache/assets/indexes/26.1.json"), paths.assetIndex("26.1"));
        assertEquals(Path.of("/cache/assets/objects/de/deadbeef00"), paths.assetObject("deadbeef00"));
    }

    @Test
    void nativesPaths() {
        assertEquals(Path.of("/cache/natives/26.1/linux-x64"), paths.nativesDir("26.1", "linux-x64"));
    }

    @Test
    void assetObjectRejectsShortHash() {
        assertThrows(IllegalArgumentException.class, () -> paths.assetObject("a"));
        assertThrows(IllegalArgumentException.class, () -> paths.assetObject(""));
    }
}
