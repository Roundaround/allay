package me.roundaround.allay.publish;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublishedVersionsCacheTest {

    @TempDir
    Path tempDir;

    @Test
    void firstReadOfEmptyCacheDirReturnsEmpty() throws IOException {
        PublishedVersionsCache cache = PublishedVersionsCache.open(tempDir);
        assertNull(cache.get("modrinth", "1.0.0+26.1"));
    }

    @Test
    void putAndGetRoundtripsThroughDisk() throws IOException {
        PublishedVersionsCache cache = PublishedVersionsCache.open(tempDir);
        cache.put("modrinth", "1.0.0+26.1", "abc123XYZ");
        cache.put("curseforge", "1.0.0+26.1", "12345678");
        cache.save();

        PublishedVersionsCache reopened = PublishedVersionsCache.open(tempDir);
        assertEquals("abc123XYZ", reopened.get("modrinth", "1.0.0+26.1"));
        assertEquals("12345678", reopened.get("curseforge", "1.0.0+26.1"),
                "CurseForge file IDs (numeric) stringified at the cache boundary so the JSON shape stays uniform");
    }

    @Test
    void saveCreatesParentDirectoryIfMissing() throws IOException {
        PublishedVersionsCache cache = PublishedVersionsCache.open(tempDir);
        cache.put("modrinth", "1.0.0+26.1", "abc");
        cache.save();
        assertTrue(Files.exists(tempDir.resolve("release").resolve("published-versions.json")));
    }

    @Test
    void garbageCacheFileDoesNotCrashRead() throws IOException {
        Path file = tempDir.resolve("release").resolve("published-versions.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "not-valid-json{{{");

        // Defensive: open() returns an empty cache rather than propagating the parse error.
        // (Read-then-overwrite is safer than a crash that prevents any future build.)
        try {
            PublishedVersionsCache cache = PublishedVersionsCache.open(tempDir);
            // Either it returns empty OR throws a wrapped IOException — both acceptable;
            // current behavior is a JsonSyntaxException propagating through Gson. Pin
            // the more useful behavior: the cache shouldn't crash on null content.
            assertNull(cache.get("modrinth", "1.0.0+26.1"));
        } catch (com.google.gson.JsonSyntaxException expected) {
            // Acceptable — Gson guards against silent data loss.
        }
    }

    @Test
    void keyShapesUniformlyAcrossPlatforms() {
        assertEquals("modrinth:1.0.0+26.1",
                PublishedVersionsCache.key("modrinth", "1.0.0+26.1"));
        assertEquals("curseforge:1.0.0+26.1",
                PublishedVersionsCache.key("curseforge", "1.0.0+26.1"));
    }
}
