package me.roundaround.allay.game;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AssetIndexTest {

    @Test
    void parsesObjectsMap() {
        String json = """
                {
                  "objects": {
                    "minecraft/sounds/click.ogg": {"hash": "deadbeef00", "size": 1024},
                    "minecraft/lang/en_us.json": {"hash": "cafebabe00", "size": 2048}
                  }
                }
                """;

        AssetIndex idx = new Gson().fromJson(json, AssetIndex.class);
        assertEquals(2, idx.objects().size());
        AssetIndex.AssetObject sound = idx.objects().get("minecraft/sounds/click.ogg");
        assertEquals("deadbeef00", sound.hash());
        assertEquals(1024L, sound.size());

        AssetIndex.AssetObject lang = idx.objects().get("minecraft/lang/en_us.json");
        assertEquals("cafebabe00", lang.hash());
        assertEquals(2048L, lang.size());
    }

    @Test
    void emptyObjectsParsesCleanly() {
        AssetIndex idx = new Gson().fromJson("{\"objects\":{}}", AssetIndex.class);
        assertTrue(idx.objects().isEmpty());
    }
}
