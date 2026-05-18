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

class QuiltSourceManifestUpdaterTest {

    private final QuiltSourceManifestUpdater updater = new QuiltSourceManifestUpdater();

    @Test
    void writesInjectedInterfacesUnderQuiltLoaderKeyWithSlashedNames() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));

        SourceManifestUpdater.UpdateResult result = updater.update("""
                {
                  "schema_version": 1,
                  "quilt_loader": {"id": "testmod"}
                }
                """, injections);

        assertTrue(result.sidecars().isEmpty(),
                "Quilt is inline-only — no sidecar files");

        JsonObject json = JsonParser.parseString(result.manifestContent()).getAsJsonObject();
        JsonObject ql = json.getAsJsonObject("quilt_loader");
        assertTrue(ql.has("injected_interfaces"));
        JsonObject section = ql.getAsJsonObject("injected_interfaces");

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
        var arr = json.getAsJsonObject("quilt_loader")
                .getAsJsonObject("injected_interfaces")
                .getAsJsonArray("net/minecraft/entity/Entity");

        assertEquals(2, arr.size());
        assertEquals("com/example/testmod/Edible", arr.get(0).getAsString(),
                "Alpha sort: Edible before Mountable");
        assertEquals("com/example/testmod/Mountable", arr.get(1).getAsString());
    }

    @Test
    void preservesUnrelatedQuiltLoaderSiblings() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));

        String content = updater.update("""
                {
                  "schema_version": 1,
                  "quilt_loader": {
                    "id": "testmod",
                    "group": "com.example",
                    "version": "1.0.0",
                    "metadata": {"name": "Test Mod"}
                  }
                }
                """, injections).manifestContent();

        JsonObject json = JsonParser.parseString(content).getAsJsonObject();
        JsonObject ql = json.getAsJsonObject("quilt_loader");
        assertEquals("testmod", ql.get("id").getAsString());
        assertEquals("com.example", ql.get("group").getAsString());
        assertEquals("1.0.0", ql.get("version").getAsString());
        assertEquals("Test Mod",
                ql.getAsJsonObject("metadata").get("name").getAsString());
    }

    @Test
    void replacesExistingInjectedInterfacesEntry() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.NewIface",
                new TreeSet<>(Set.of("net.minecraft.entity.Player")));

        String content = updater.update("""
                {
                  "quilt_loader": {
                    "id": "testmod",
                    "injected_interfaces": {
                      "net/minecraft/entity/Entity": ["com/example/testmod/StaleIface"]
                    }
                  }
                }
                """, injections).manifestContent();

        JsonObject json = JsonParser.parseString(content).getAsJsonObject();
        JsonObject ii = json.getAsJsonObject("quilt_loader")
                .getAsJsonObject("injected_interfaces");
        // Replaced — stale entry gone, new one present.
        assertFalse(ii.has("net/minecraft/entity/Entity"));
        assertTrue(ii.has("net/minecraft/entity/Player"));
    }

    @Test
    void emptyInjectionsRemovesExistingKeyAndDropsEmptyQuiltLoader() {
        String content = updater.update("""
                {
                  "schema_version": 1,
                  "quilt_loader": {
                    "injected_interfaces": {
                      "net/minecraft/entity/Entity": ["com/example/testmod/Mountable"]
                    }
                  }
                }
                """, new TreeMap<>()).manifestContent();

        JsonObject json = JsonParser.parseString(content).getAsJsonObject();
        // quilt_loader contained ONLY injected_interfaces → drop the whole object.
        assertFalse(json.has("quilt_loader"),
                "quilt_loader dropped when its only entry was injected_interfaces: " + content);
    }

    @Test
    void emptyInjectionsPreservesSiblingsWhenDroppingKey() {
        String content = updater.update("""
                {
                  "quilt_loader": {
                    "id": "testmod",
                    "injected_interfaces": {
                      "net/minecraft/entity/Entity": ["com/example/testmod/Mountable"]
                    }
                  }
                }
                """, new TreeMap<>()).manifestContent();

        JsonObject json = JsonParser.parseString(content).getAsJsonObject();
        JsonObject ql = json.getAsJsonObject("quilt_loader");
        assertEquals("testmod", ql.get("id").getAsString());
        assertFalse(ql.has("injected_interfaces"));
    }

    @Test
    void emptyInjectionsAndNoExistingEntryReturnsContentVerbatim() {
        String input = """
                {
                  "quilt_loader": {"id": "testmod"}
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
        assertTrue(json.has("quilt_loader"));
        assertTrue(json.getAsJsonObject("quilt_loader").has("injected_interfaces"));
    }
}
