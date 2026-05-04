package me.roundaround.allay.injections;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("unchecked")
class TomlSourceManifestUpdaterTest {

    private final TomlSourceManifestUpdater updater = new TomlSourceManifestUpdater();

    @Test
    void writesInterfaceInjectionsKeyAndJsonSidecar() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));

        SourceManifestUpdater.UpdateResult result = updater.update("""
                modLoader = "javafml"
                loaderVersion = "[1,)"

                [[mods]]
                modId = "testmod"
                version = "0.1.0"
                """, injections);

        // Manifest gains the interfaceInjections key on [[mods]].
        CommentedConfig parsed = TomlFormat.instance().createParser()
                .parse(new StringReader(result.manifestContent()));
        Config modsEntry = ((List<Config>) parsed.get("mods")).get(0);
        assertEquals(TomlSourceManifestUpdater.DEFAULT_SIDECAR_RELATIVE_PATH,
                modsEntry.get("interfaceInjections"),
                "interfaceInjections key set to conventional sidecar path");

        // Sidecar carries the inverted, slashed map.
        assertEquals(1, result.sidecars().size());
        SourceManifestUpdater.SidecarFile sidecar = result.sidecars().get(0);
        assertEquals("META-INF/interface_injections.json", sidecar.relativePath());
        assertNotNull(sidecar.content());

        JsonObject json = JsonParser.parseString(sidecar.content()).getAsJsonObject();
        assertTrue(json.has("net/minecraft/entity/Entity"),
                "Target keyed by slashed FQN: " + sidecar.content());
        JsonArray ifaces = json.getAsJsonArray("net/minecraft/entity/Entity");
        assertEquals(1, ifaces.size());
        assertEquals("com/example/testmod/Mountable", ifaces.get(0).getAsString());
    }

    @Test
    void multipleInterfacesOnSameTargetSortAlphabetically() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));
        injections.put("com.example.testmod.Edible",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));

        SourceManifestUpdater.UpdateResult result = updater.update("""
                [[mods]]
                modId = "testmod"
                """, injections);

        JsonObject json = JsonParser.parseString(result.sidecars().get(0).content()).getAsJsonObject();
        JsonArray arr = json.getAsJsonArray("net/minecraft/entity/Entity");
        assertEquals(2, arr.size());
        assertEquals("com/example/testmod/Edible", arr.get(0).getAsString(),
                "Alpha sort: Edible before Mountable");
        assertEquals("com/example/testmod/Mountable", arr.get(1).getAsString());
    }

    @Test
    void preservesUnrelatedTopLevelAndModsKeys() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));

        SourceManifestUpdater.UpdateResult result = updater.update("""
                modLoader = "javafml"
                loaderVersion = "[1,)"
                license = "MIT"

                [[mods]]
                modId = "testmod"
                version = "0.1.0"
                displayName = "Test Mod"
                description = "Hand-written description"
                """, injections);

        CommentedConfig parsed = TomlFormat.instance().createParser()
                .parse(new StringReader(result.manifestContent()));
        assertEquals("javafml", parsed.get("modLoader"));
        assertEquals("[1,)", parsed.get("loaderVersion"));
        assertEquals("MIT", parsed.get("license"));

        Config modsEntry = ((List<Config>) parsed.get("mods")).get(0);
        assertEquals("testmod", modsEntry.get("modId"));
        assertEquals("0.1.0", modsEntry.get("version"));
        assertEquals("Test Mod", modsEntry.get("displayName"));
        assertEquals("Hand-written description", modsEntry.get("description"));
    }

    @Test
    void emptyInjectionsRemovesKeyAndDeletesSidecar() {
        SourceManifestUpdater.UpdateResult result = updater.update("""
                [[mods]]
                modId = "testmod"
                interfaceInjections = "META-INF/interface_injections.json"
                """, new TreeMap<>());

        CommentedConfig parsed = TomlFormat.instance().createParser()
                .parse(new StringReader(result.manifestContent()));
        Config modsEntry = ((List<Config>) parsed.get("mods")).get(0);
        assertNull(modsEntry.get("interfaceInjections"),
                "interfaceInjections key removed from [[mods]]");

        // Sidecar marked for deletion.
        assertEquals(1, result.sidecars().size());
        SourceManifestUpdater.SidecarFile sidecar = result.sidecars().get(0);
        assertTrue(sidecar.isDelete(),
                "Sidecar deletion requested when injections empty: " + sidecar);
        assertEquals("META-INF/interface_injections.json", sidecar.relativePath());
    }

    @Test
    void emptyInjectionsAndNoExistingKeyReturnsVerbatim() {
        String input = """
                [[mods]]
                modId = "testmod"
                """;
        SourceManifestUpdater.UpdateResult result = updater.update(input, new TreeMap<>());
        assertEquals(input, result.manifestContent(),
                "No-op verbatim return");
        assertTrue(result.sidecars().isEmpty(),
                "No sidecar work when there's nothing to do");
    }

    @Test
    void respectsConsumerCustomSidecarPathOnDelete() {
        // Consumer might point at a non-default JSON path; on empty-resolve
        // we should request deletion of THAT path, not the default.
        SourceManifestUpdater.UpdateResult result = updater.update("""
                [[mods]]
                modId = "testmod"
                interfaceInjections = "META-INF/custom_injection_path.json"
                """, new TreeMap<>());

        SourceManifestUpdater.SidecarFile sidecar = result.sidecars().get(0);
        assertEquals("META-INF/custom_injection_path.json", sidecar.relativePath(),
                "Delete targets the path the consumer had set, not the default");
    }

    @Test
    void rewritesNonDefaultPathToConventionOnNonEmptyResolve() {
        // The task documents `updateInterfaceInjections` as the source of
        // truth for this key — so on a non-empty resolve, even a custom
        // path gets rewritten to the convention.
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));

        SourceManifestUpdater.UpdateResult result = updater.update("""
                [[mods]]
                modId = "testmod"
                interfaceInjections = "META-INF/old_path.json"
                """, injections);

        CommentedConfig parsed = TomlFormat.instance().createParser()
                .parse(new StringReader(result.manifestContent()));
        Config modsEntry = ((List<Config>) parsed.get("mods")).get(0);
        assertEquals(TomlSourceManifestUpdater.DEFAULT_SIDECAR_RELATIVE_PATH,
                modsEntry.get("interfaceInjections"));
    }

    @Test
    void emptySourceContentProducesValidManifestWithModsEntry() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of("net.minecraft.entity.Entity")));

        SourceManifestUpdater.UpdateResult result = updater.update("", injections);

        CommentedConfig parsed = TomlFormat.instance().createParser()
                .parse(new StringReader(result.manifestContent()));
        Config modsEntry = ((List<Config>) parsed.get("mods")).get(0);
        assertEquals(TomlSourceManifestUpdater.DEFAULT_SIDECAR_RELATIVE_PATH,
                modsEntry.get("interfaceInjections"));
    }

    @Test
    void multipleTargetsForOneInterfaceAllAppearInSidecar() {
        TreeMap<String, TreeSet<String>> injections = new TreeMap<>();
        injections.put("com.example.testmod.Mountable",
                new TreeSet<>(Set.of(
                        "net.minecraft.entity.Entity",
                        "net.minecraft.entity.LivingEntity")));

        SourceManifestUpdater.UpdateResult result = updater.update("""
                [[mods]]
                modId = "testmod"
                """, injections);

        JsonObject json = JsonParser.parseString(result.sidecars().get(0).content()).getAsJsonObject();
        assertTrue(json.has("net/minecraft/entity/Entity"));
        assertTrue(json.has("net/minecraft/entity/LivingEntity"));
        // Both lists carry the single interface.
        assertEquals("com/example/testmod/Mountable",
                json.getAsJsonArray("net/minecraft/entity/Entity").get(0).getAsString());
        assertEquals("com/example/testmod/Mountable",
                json.getAsJsonArray("net/minecraft/entity/LivingEntity").get(0).getAsString());
    }
}
