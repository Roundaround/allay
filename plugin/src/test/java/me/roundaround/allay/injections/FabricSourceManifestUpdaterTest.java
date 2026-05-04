package me.roundaround.allay.injections;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FabricSourceManifestUpdaterTest {

    private final FabricSourceManifestUpdater updater = new FabricSourceManifestUpdater();

    @Test
    void writesInjectedInterfacesIntoCustomKeyWithSlashedNames() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));

        SourceManifestUpdater.UpdateResult result = updater.update("""
                {
                  "schemaVersion": 1,
                  "id": "testmod"
                }
                """, injections);

        assertTrue(result.sidecars().isEmpty(),
                "Fabric is inline-only — no sidecar files");

        JsonObject json = JsonParser.parseString(result.manifestContent()).getAsJsonObject();
        assertTrue(json.has("custom"), "custom block created: " + result.manifestContent());
        JsonObject custom = json.getAsJsonObject("custom");
        assertTrue(custom.has("loom:injected_interfaces"));
        JsonObject section = custom.getAsJsonObject("loom:injected_interfaces");

        // Inversion: target → interfaces. Both with slashed names.
        assertTrue(section.has("net/minecraft/entity/Entity"),
                "Target keyed by slashed FQN: " + section);
        var ifaces = section.getAsJsonArray("net/minecraft/entity/Entity");
        assertEquals(1, ifaces.size());
        assertEquals("com/example/testmod/Mountable", ifaces.get(0).getAsString());
    }

    @Test
    void multipleInterfacesOnSameTargetMergeIntoOneSortedArray() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));
        injections.put("com.example.testmod.Edible",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));

        String content = updater.update("{}", injections).manifestContent();
        JsonObject json = JsonParser.parseString(content).getAsJsonObject();
        var arr = json.getAsJsonObject("custom")
                .getAsJsonObject("loom:injected_interfaces")
                .getAsJsonArray("net/minecraft/entity/Entity");

        // Two interfaces on the same target → both in the array, alpha-sorted.
        assertEquals(2, arr.size());
        assertEquals("com/example/testmod/Edible", arr.get(0).getAsString(),
                "Alpha sort: Edible before Mountable");
        assertEquals("com/example/testmod/Mountable", arr.get(1).getAsString());
    }

    @Test
    void preservesUnrelatedTopLevelKeys() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));

        String content = updater.update("""
                {
                  "schemaVersion": 1,
                  "id": "testmod",
                  "name": "Test Mod",
                  "depends": {"minecraft": "26.1.*"}
                }
                """, injections).manifestContent();

        JsonObject json = JsonParser.parseString(content).getAsJsonObject();
        assertEquals(1, json.get("schemaVersion").getAsInt());
        assertEquals("testmod", json.get("id").getAsString());
        assertEquals("Test Mod", json.get("name").getAsString());
        assertEquals("26.1.*",
                json.getAsJsonObject("depends").get("minecraft").getAsString());
    }

    @Test
    void preservesOtherCustomEntries() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));

        String content = updater.update("""
                {
                  "id": "testmod",
                  "custom": {
                    "modmenu": {"badges": ["library"]},
                    "loom:injected_interfaces": {}
                  }
                }
                """, injections).manifestContent();

        JsonObject json = JsonParser.parseString(content).getAsJsonObject();
        JsonObject custom = json.getAsJsonObject("custom");
        // Other custom entries preserved.
        assertTrue(custom.has("modmenu"));
        assertEquals("library",
                custom.getAsJsonObject("modmenu").getAsJsonArray("badges").get(0).getAsString());
        // Our key got rewritten with the new injections.
        assertTrue(custom.has("loom:injected_interfaces"));
        assertTrue(custom.getAsJsonObject("loom:injected_interfaces")
                .has("net/minecraft/entity/Entity"));
    }

    @Test
    void emptyInjectionsRemovesExistingKey() {
        String content = updater.update("""
                {
                  "id": "testmod",
                  "custom": {
                    "loom:injected_interfaces": {
                      "net/minecraft/entity/Entity": ["com/example/testmod/Mountable"]
                    }
                  }
                }
                """, new TreeMap<>()).manifestContent();

        JsonObject json = JsonParser.parseString(content).getAsJsonObject();
        // The custom block had only injected_interfaces — should be dropped entirely.
        assertFalse(json.has("custom"),
                "custom dropped when its only entry was loom:injected_interfaces: " + content);
    }

    @Test
    void emptyInjectionsPreservesOtherCustomEntries() {
        String content = updater.update("""
                {
                  "id": "testmod",
                  "custom": {
                    "modmenu": {"badges": ["library"]},
                    "loom:injected_interfaces": {
                      "net/minecraft/entity/Entity": ["com/example/testmod/Mountable"]
                    }
                  }
                }
                """, new TreeMap<>()).manifestContent();

        JsonObject json = JsonParser.parseString(content).getAsJsonObject();
        assertTrue(json.has("custom"),
                "custom retained because modmenu still lives in it");
        JsonObject custom = json.getAsJsonObject("custom");
        assertTrue(custom.has("modmenu"));
        assertFalse(custom.has("loom:injected_interfaces"));
    }

    @Test
    void emptyInjectionsAndNoExistingEntryReturnsContentVerbatim() {
        // No-op case: nothing to add and nothing to remove.
        String input = """
                {
                  "id": "testmod"
                }
                """;
        SourceManifestUpdater.UpdateResult result = updater.update(input, new TreeMap<>());
        assertEquals(input, result.manifestContent(), "Verbatim return when there's nothing to do");
        assertTrue(result.sidecars().isEmpty());
    }

    @Test
    void emptySourceContentProducesValidManifestWithJustInjections() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));

        String content = updater.update("", injections).manifestContent();

        JsonObject json = JsonParser.parseString(content).getAsJsonObject();
        assertTrue(json.has("custom"));
        assertTrue(json.getAsJsonObject("custom")
                .has("loom:injected_interfaces"));
    }
}
