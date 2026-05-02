package me.roundaround.allay.game;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VersionMetadataTest {

    @Test
    void parsesDownloadsAndAssetIndex() {
        String json = """
                {
                  "id": "26.1",
                  "downloads": {
                    "client": {"sha1": "aaaa", "size": 1000, "url": "https://example.invalid/c.jar"},
                    "server": {"sha1": "bbbb", "size": 2000, "url": "https://example.invalid/s.jar"}
                  },
                  "assetIndex": {"id": "26.1", "sha1": "cccc", "size": 100, "totalSize": 500, "url": "https://example.invalid/idx.json"}
                }
                """;

        VersionMetadata meta = new Gson().fromJson(json, VersionMetadata.class);
        assertEquals("26.1", meta.id());
        assertEquals("aaaa", meta.downloads().client().sha1());
        assertEquals(1000L, meta.downloads().client().size());
        assertEquals("https://example.invalid/c.jar", meta.downloads().client().url());
        assertEquals("bbbb", meta.downloads().server().sha1());
        assertEquals("cccc", meta.assetIndex().sha1());
        assertEquals(500L, meta.assetIndex().totalSize());
    }
}
