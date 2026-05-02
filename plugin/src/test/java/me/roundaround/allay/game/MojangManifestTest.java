package me.roundaround.allay.game;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MojangManifestTest {

    private static final String SAMPLE_JSON = """
            {
              "latest": {"release": "26.1", "snapshot": "26.2-pre1"},
              "versions": [
                {"id": "26.1", "type": "release", "url": "https://example.invalid/26.1.json", "sha1": "deadbeef00000000000000000000000000000000", "time": "2026-01-01T00:00:00+00:00", "releaseTime": "2026-01-01T00:00:00+00:00", "complianceLevel": 1},
                {"id": "26.0", "type": "release", "url": "https://example.invalid/26.0.json", "sha1": "cafebabe00000000000000000000000000000000", "time": "2025-12-01T00:00:00+00:00", "releaseTime": "2025-12-01T00:00:00+00:00", "complianceLevel": 1}
              ]
            }
            """;

    @Test
    void parsesLatestAndVersionEntries() {
        MojangManifest manifest = new Gson().fromJson(SAMPLE_JSON, MojangManifest.class);

        assertEquals("26.1", manifest.latest().release());
        assertEquals("26.2-pre1", manifest.latest().snapshot());
        assertEquals(2, manifest.versions().size());

        MojangManifest.VersionEntry first = manifest.versions().get(0);
        assertEquals("26.1", first.id());
        assertEquals("release", first.type());
        assertEquals("https://example.invalid/26.1.json", first.url());
        assertEquals("deadbeef00000000000000000000000000000000", first.sha1());
    }

    @Test
    void findVersionReturnsMatchingEntry() {
        MojangManifest manifest = new Gson().fromJson(SAMPLE_JSON, MojangManifest.class);
        assertTrue(manifest.findVersion("26.0").isPresent());
        assertEquals("cafebabe00000000000000000000000000000000",
                manifest.findVersion("26.0").orElseThrow().sha1());
    }

    @Test
    void findVersionMissReturnsEmpty() {
        MojangManifest manifest = new Gson().fromJson(SAMPLE_JSON, MojangManifest.class);
        assertTrue(manifest.findVersion("99.9").isEmpty());
    }
}
