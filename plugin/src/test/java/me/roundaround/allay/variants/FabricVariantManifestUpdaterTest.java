package me.roundaround.allay.variants;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class FabricVariantManifestUpdaterTest {

    private final FabricVariantManifestUpdater updater = new FabricVariantManifestUpdater();

    @Test
    void appendsVariantSuffixToNameAndInjectsBeforeFooter() {
        String source = """
                {
                  "schemaVersion": 1,
                  "id": "testmod",
                  "name": "Test Mod",
                  "description": "Original. Built with Allay v0.1.0-SNAPSHOT."
                }
                """;
        String result = updater.update(source, "ALPHA");
        JsonObject root = parse(result);
        assertEquals("Test Mod (ALPHA)", root.get("name").getAsString());
        assertEquals("Original. Mod variant: ALPHA. Built with Allay v0.1.0-SNAPSHOT.",
                root.get("description").getAsString());
        // Other fields untouched.
        assertEquals(1, root.get("schemaVersion").getAsInt());
        assertEquals("testmod", root.get("id").getAsString());
    }

    @Test
    void emptyNameStillGetsVariantSuffix() {
        String source = """
                {
                  "id": "testmod",
                  "description": "Built with Allay v0.1.0-SNAPSHOT."
                }
                """;
        String result = updater.update(source, "BETA");
        JsonObject root = parse(result);
        assertEquals(" (BETA)", root.get("name").getAsString());
    }

    @Test
    void nullOrBlankSourceReturnedUnchanged() {
        assertSame(null, updater.update(null, "ALPHA"));
        assertEquals("", updater.update("", "ALPHA"));
        assertEquals("   ", updater.update("   ", "ALPHA"));
    }

    private static JsonObject parse(String json) {
        JsonElement el = JsonParser.parseString(json);
        return el.getAsJsonObject();
    }
}
