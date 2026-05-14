package me.roundaround.allay.resources;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.roundaround.allay.annotations.ScanResult;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FabricManifestPatcherTest {

    private final FabricManifestPatcher patcher = new FabricManifestPatcher();

    @Test
    void emptySourceFillsTopLevelDefaultsAndExpandsTokens() {
        String out = patcher.patch(null, ctx().build()).manifestContent();
        JsonObject root = parse(out);
        assertEquals(1, root.get("schemaVersion").getAsInt());
        assertEquals("testmod", root.get("id").getAsString());
        assertEquals("0.1.0+26.1", root.get("version").getAsString());
        assertEquals("assets/testmod/icon.png", root.get("icon").getAsString());
        assertEquals("*", root.get("environment").getAsString());
        // Footer ends up as the entire description when no source description was set.
        assertEquals("Built with Allay v0.1.0-SNAPSHOT.", root.get("description").getAsString());
    }

    @Test
    void existingTopLevelKeysPreserved() {
        String source = """
                {
                  "schemaVersion": 1,
                  "id": "custom",
                  "name": "Custom Mod",
                  "version": "9.9.9",
                  "icon": "assets/custom/icon.png",
                  "environment": "client",
                  "description": "Original description.",
                  "license": "MIT"
                }
                """;
        String out = patcher.patch(source, ctx().build()).manifestContent();
        JsonObject root = parse(out);
        assertEquals("custom", root.get("id").getAsString());
        assertEquals("9.9.9", root.get("version").getAsString());
        assertEquals("client", root.get("environment").getAsString());
        assertEquals("MIT", root.get("license").getAsString());
        assertEquals("Original description. Built with Allay v0.1.0-SNAPSHOT.",
                root.get("description").getAsString());
    }

    @Test
    void footerNotDuplicatedOnSecondPatch() {
        String firstPass = patcher.patch(null, ctx().build()).manifestContent();
        String secondPass = patcher.patch(firstPass, ctx().build()).manifestContent();
        JsonObject root = parse(secondPass);
        // The footer should appear exactly once even though we patched twice.
        String description = root.get("description").getAsString();
        int count = 0;
        int idx = 0;
        while ((idx = description.indexOf("Built with Allay", idx)) >= 0) {
            count++;
            idx++;
        }
        assertEquals(1, count, "Footer not duplicated. description=" + description);
    }

    @Test
    void entrypointsMergedAndSortedInCanonicalTypeOrder() {
        Map<String, List<String>> entrypoints = new LinkedHashMap<>();
        entrypoints.put("server", List.of("com.example.MyModServer"));
        entrypoints.put("modmenu", List.of("com.example.MyModMenu"));
        entrypoints.put("main", List.of("com.example.MyMod"));
        entrypoints.put("client", List.of("com.example.MyModClient"));
        entrypoints.put("preLaunch", List.of("com.example.MyPreLaunch"));
        entrypoints.put("zextra", List.of("com.example.Z"));
        entrypoints.put("aextra", List.of("com.example.A"));

        ScanResult scan = new ScanResult(entrypoints, Map.of(), Map.of());
        String out = patcher.patch(null, ctx().scanResult(scan).build()).manifestContent();
        JsonObject root = parse(out);

        // Walk the rendered string to verify key order: main → client → server → preLaunch → modmenu → aextra → zextra
        String rendered = out;
        int mainAt = rendered.indexOf("\"main\"");
        int clientAt = rendered.indexOf("\"client\"");
        int serverAt = rendered.indexOf("\"server\"");
        int preLaunchAt = rendered.indexOf("\"preLaunch\"");
        int modmenuAt = rendered.indexOf("\"modmenu\"");
        int aExtraAt = rendered.indexOf("\"aextra\"");
        int zExtraAt = rendered.indexOf("\"zextra\"");
        assertTrue(mainAt > 0 && mainAt < clientAt && clientAt < serverAt
                        && serverAt < preLaunchAt && preLaunchAt < modmenuAt
                        && modmenuAt < aExtraAt && aExtraAt < zExtraAt,
                "Entrypoint types out of canonical order. rendered=" + rendered);

        JsonObject ep = root.getAsJsonObject("entrypoints");
        assertEquals("com.example.MyMod", ep.getAsJsonArray("main").get(0).getAsString());
        assertEquals("com.example.MyModMenu", ep.getAsJsonArray("modmenu").get(0).getAsString());
    }

    @Test
    void existingEntrypointsUnionWithDiscovered() {
        String source = """
                {
                  "entrypoints": {
                    "main": ["com.example.UserAdded"]
                  }
                }
                """;
        Map<String, List<String>> discovered = Map.of(
                "main", List.of("com.example.AutoDiscovered"));
        ScanResult scan = new ScanResult(discovered, Map.of(), Map.of());
        String out = patcher.patch(source, ctx().scanResult(scan).build()).manifestContent();
        JsonObject root = parse(out);
        var mainArr = root.getAsJsonObject("entrypoints").getAsJsonArray("main");
        assertEquals(2, mainArr.size());
        assertTrue(rendersContains(out, "com.example.UserAdded"));
        assertTrue(rendersContains(out, "com.example.AutoDiscovered"));
    }

    @Test
    void mixinConfigsAddedAndSortedAndDeduped() {
        String source = """
                {
                  "mixins": ["existing.mixins.json"]
                }
                """;
        String out = patcher.patch(source,
                ctx().mixinConfigFilenames(List.of("zeta.mixins.json", "alpha.mixins.json", "existing.mixins.json")).build()).manifestContent();
        JsonObject root = parse(out);
        var mixinsArr = root.getAsJsonArray("mixins");
        // Sorted alphabetically: alpha, existing, zeta — deduped existing → 3 entries.
        assertEquals(3, mixinsArr.size());
        assertEquals("alpha.mixins.json", mixinsArr.get(0).getAsString());
        assertEquals("existing.mixins.json", mixinsArr.get(1).getAsString());
        assertEquals("zeta.mixins.json", mixinsArr.get(2).getAsString());
    }

    @Test
    void injectedInterfacesInvertedAndKeyedByTargetWithSlashes() {
        Map<String, List<String>> ifaceToTargets = Map.of(
                "com.example.HasCustomName", List.of(
                        "net.minecraft.world.entity.player.Player",
                        "net.minecraft.world.entity.decoration.ArmorStand"));
        ScanResult scan = new ScanResult(Map.of(), Map.of(), ifaceToTargets);

        String out = patcher.patch(null, ctx().scanResult(scan).build()).manifestContent();
        JsonObject root = parse(out);
        JsonObject injected = root.getAsJsonObject("custom").getAsJsonObject("loom:injected_interfaces");

        // Output keyed by TARGET class with slashes; values are the interfaces (also slashed).
        assertTrue(injected.has("net/minecraft/world/entity/player/Player"));
        assertTrue(injected.has("net/minecraft/world/entity/decoration/ArmorStand"));
        assertEquals("com/example/HasCustomName",
                injected.getAsJsonArray("net/minecraft/world/entity/player/Player").get(0).getAsString());
    }

    @Test
    void minecraftDependencyMaskedToWildcardPatch() {
        String out = patcher.patch(null, ctx().minecraftVersion("26.1.2").build()).manifestContent();
        JsonObject root = parse(out);
        assertEquals("26.1.*", root.getAsJsonObject("depends").get("minecraft").getAsString());
    }

    @Test
    void existingDependsMinecraftPreserved() {
        String source = """
                {
                  "depends": {"minecraft": "26.1.5"}
                }
                """;
        String out = patcher.patch(source, ctx().minecraftVersion("26.1.2").build()).manifestContent();
        JsonObject root = parse(out);
        assertEquals("26.1.5", root.getAsJsonObject("depends").get("minecraft").getAsString(),
                "existing user-set depends.minecraft is preserved verbatim");
    }

    @Test
    void fabricApiDependencyAddedWhenVersionSet() {
        String out = patcher.patch(null, ctx().fabricApiVersion("0.100.0").build()).manifestContent();
        JsonObject root = parse(out);
        assertEquals("*", root.getAsJsonObject("depends").get("fabric-api").getAsString());
    }

    @Test
    void fabricApiDependencyOmittedWhenVersionUnset() {
        String out = patcher.patch(null, ctx().fabricApiVersion(null).build()).manifestContent();
        JsonObject root = parse(out);
        assertFalse(root.getAsJsonObject("depends").has("fabric-api"));
    }

    @Test
    void accessWidenerFieldEmittedWhenPathProvided() {
        // SPEC §5.17 step 3 (Fabric): top-level `accessWidener` field
        // pointing at the JAR-root file (consumer-namespaced .classtweaker).
        // The JSON field name stays as `accessWidener` for backwards
        // compatibility with the Fabric Loader's existing reader; the
        // VALUE is the `.classtweaker` filename (the Class Tweakers spec
        // is the successor to access wideners but Fabric kept the field
        // name).
        String out = patcher.patch(null, ctx()
                .accessTransformsPath("testmod.classtweaker").build()).manifestContent();
        JsonObject root = parse(out);
        assertEquals("testmod.classtweaker", root.get("accessWidener").getAsString());
    }

    @Test
    void accessWidenerFieldOmittedWhenPathAbsent() {
        // No class-tweaker path set on the context (consumer didn't
        // author one) → patched manifest has no `accessWidener` field.
        String out = patcher.patch(null, ctx().build()).manifestContent();
        JsonObject root = parse(out);
        assertFalse(root.has("accessWidener"),
                "accessWidener field omitted when no class-tweaker path: " + out);
    }

    @Test
    void existingAccessWidenerPreserved() {
        // Consumer manually declared the field — patcher leaves it
        // untouched (consumer's choice wins, matching the rest of the
        // patcher's tie-breaking).
        String source = """
                {
                  "schemaVersion": 1,
                  "id": "testmod",
                  "accessWidener": "custom.classtweaker"
                }
                """;
        String out = patcher.patch(source, ctx()
                .accessTransformsPath("testmod.classtweaker").build()).manifestContent();
        JsonObject root = parse(out);
        assertEquals("custom.classtweaker", root.get("accessWidener").getAsString());
    }

    @Test
    void unmatchedTokensLeftInPlaceInUserStrings() {
        String source = """
                {
                  "name": "${unknownToken}"
                }
                """;
        String out = patcher.patch(source, ctx().build()).manifestContent();
        JsonObject root = parse(out);
        assertEquals("${unknownToken}", root.get("name").getAsString());
    }

    private static JsonObject parse(String json) {
        JsonElement el = JsonParser.parseString(json);
        return el.getAsJsonObject();
    }

    private static boolean rendersContains(String json, String needle) {
        return json.contains("\"" + needle + "\"");
    }

    private static CtxBuilder ctx() {
        return new CtxBuilder();
    }

    /** Minimal builder so each test only spells out what it cares about. */
    private static final class CtxBuilder {
        String groupId = "com.example";
        String modId = "testmod";
        String modVersion = "0.1.0";
        String minecraftVersion = "26.1";
        String loaderVersion = "0.16.0";
        String allayVersion = "0.1.0-SNAPSHOT";
        String fabricApiVersion = null;
        ScanResult scanResult = ScanResult.empty();
        List<String> mixinConfigFilenames = List.of();
        String accessTransformsPath = null;

        CtxBuilder scanResult(ScanResult s) { this.scanResult = s; return this; }
        CtxBuilder mixinConfigFilenames(List<String> f) { this.mixinConfigFilenames = f; return this; }
        CtxBuilder minecraftVersion(String mc) { this.minecraftVersion = mc; return this; }
        CtxBuilder fabricApiVersion(String v) { this.fabricApiVersion = v; return this; }
        CtxBuilder accessTransformsPath(String p) { this.accessTransformsPath = p; return this; }

        PatchContext build() {
            return new PatchContext(
                    groupId, modId, modVersion,
                    modVersion + "+" + minecraftVersion,
                    minecraftVersion, loaderVersion, allayVersion,
                    fabricApiVersion, scanResult, mixinConfigFilenames,
                    accessTransformsPath);
        }
    }
}
