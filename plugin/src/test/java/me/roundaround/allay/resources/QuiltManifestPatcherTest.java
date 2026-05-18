package me.roundaround.allay.resources;

import com.google.gson.JsonArray;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuiltManifestPatcherTest {

    private final QuiltManifestPatcher patcher = new QuiltManifestPatcher();

    @Test
    void emptySourceFillsTopLevelDefaultsAndExpandsTokens() {
        String out = patcher.patch(null, ctx().build()).manifestContent();
        JsonObject root = parse(out);
        assertEquals(1, root.get("schema_version").getAsInt());
        JsonObject ql = root.getAsJsonObject("quilt_loader");
        assertEquals("com.example", ql.get("group").getAsString());
        assertEquals("testmod", ql.get("id").getAsString());
        assertEquals("0.1.0+26.1", ql.get("version").getAsString());
        JsonObject metadata = ql.getAsJsonObject("metadata");
        assertEquals("assets/testmod/icon.png", metadata.get("icon").getAsString());
        // Footer ends up as the entire description when no source description was set.
        assertEquals("Built with Allay v0.1.0-SNAPSHOT.", metadata.get("description").getAsString());
    }

    @Test
    void existingTopLevelKeysPreserved() {
        String source = """
                {
                  "schema_version": 1,
                  "quilt_loader": {
                    "group": "com.custom",
                    "id": "custom",
                    "version": "9.9.9",
                    "metadata": {
                      "name": "Custom Mod",
                      "description": "Original description.",
                      "license": "MIT",
                      "icon": "assets/custom/icon.png"
                    }
                  }
                }
                """;
        String out = patcher.patch(source, ctx().build()).manifestContent();
        JsonObject root = parse(out);
        JsonObject ql = root.getAsJsonObject("quilt_loader");
        assertEquals("com.custom", ql.get("group").getAsString());
        assertEquals("custom", ql.get("id").getAsString());
        assertEquals("9.9.9", ql.get("version").getAsString());
        JsonObject metadata = ql.getAsJsonObject("metadata");
        assertEquals("Custom Mod", metadata.get("name").getAsString());
        assertEquals("MIT", metadata.get("license").getAsString());
        assertEquals("Original description. Built with Allay v0.1.0-SNAPSHOT.",
                metadata.get("description").getAsString());
    }

    @Test
    void footerNotDuplicatedOnSecondPatch() {
        String firstPass = patcher.patch(null, ctx().build()).manifestContent();
        String secondPass = patcher.patch(firstPass, ctx().build()).manifestContent();
        JsonObject root = parse(secondPass);
        String description = root.getAsJsonObject("quilt_loader")
                .getAsJsonObject("metadata").get("description").getAsString();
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

        // Walk the rendered string to verify key order: main → client → server → preLaunch → modmenu → aextra → zextra
        int mainAt = out.indexOf("\"main\"");
        int clientAt = out.indexOf("\"client\"");
        int serverAt = out.indexOf("\"server\"");
        int preLaunchAt = out.indexOf("\"preLaunch\"");
        int modmenuAt = out.indexOf("\"modmenu\"");
        int aExtraAt = out.indexOf("\"aextra\"");
        int zExtraAt = out.indexOf("\"zextra\"");
        assertTrue(mainAt > 0 && mainAt < clientAt && clientAt < serverAt
                        && serverAt < preLaunchAt && preLaunchAt < modmenuAt
                        && modmenuAt < aExtraAt && aExtraAt < zExtraAt,
                "Entrypoint types out of canonical order. rendered=" + out);

        JsonObject root = parse(out);
        JsonObject ep = root.getAsJsonObject("quilt_loader").getAsJsonObject("entrypoints");
        assertEquals("com.example.MyMod", ep.getAsJsonArray("main").get(0).getAsString());
        assertEquals("com.example.MyModMenu", ep.getAsJsonArray("modmenu").get(0).getAsString());
    }

    @Test
    void existingEntrypointsUnionWithDiscovered() {
        String source = """
                {
                  "quilt_loader": {
                    "entrypoints": {
                      "main": ["com.example.UserAdded"]
                    }
                  }
                }
                """;
        Map<String, List<String>> discovered = Map.of(
                "main", List.of("com.example.AutoDiscovered"));
        ScanResult scan = new ScanResult(discovered, Map.of(), Map.of());
        String out = patcher.patch(source, ctx().scanResult(scan).build()).manifestContent();
        JsonObject root = parse(out);
        var mainArr = root.getAsJsonObject("quilt_loader")
                .getAsJsonObject("entrypoints").getAsJsonArray("main");
        assertEquals(2, mainArr.size());
        assertTrue(rendersContains(out, "com.example.UserAdded"));
        assertTrue(rendersContains(out, "com.example.AutoDiscovered"));
    }

    @Test
    void mixinConfigsAddedAndSortedAndDeduped() {
        String source = """
                {
                  "mixin": ["existing.mixins.json"]
                }
                """;
        String out = patcher.patch(source,
                ctx().mixinConfigFilenames(List.of("zeta.mixins.json", "alpha.mixins.json", "existing.mixins.json")).build()).manifestContent();
        JsonObject root = parse(out);
        var mixinsArr = root.getAsJsonArray("mixin");
        // Sorted alphabetically: alpha, existing, zeta — deduped existing → 3 entries.
        assertEquals(3, mixinsArr.size());
        assertEquals("alpha.mixins.json", mixinsArr.get(0).getAsString());
        assertEquals("existing.mixins.json", mixinsArr.get(1).getAsString());
        assertEquals("zeta.mixins.json", mixinsArr.get(2).getAsString());
    }

    @Test
    void injectedInterfacesUnderQuiltLoaderKeyedByTargetWithSlashes() {
        Map<String, List<String>> ifaceToTargets = Map.of(
                "com.example.HasCustomName", List.of(
                        "net.minecraft.world.entity.player.Player",
                        "net.minecraft.world.entity.decoration.ArmorStand"));
        ScanResult scan = new ScanResult(Map.of(), Map.of(), ifaceToTargets);

        String out = patcher.patch(null, ctx().scanResult(scan).build()).manifestContent();
        JsonObject root = parse(out);
        // Quilt nests injected_interfaces under quilt_loader (not custom.loom: like Fabric).
        JsonObject injected = root.getAsJsonObject("quilt_loader")
                .getAsJsonObject("injected_interfaces");

        assertTrue(injected.has("net/minecraft/world/entity/player/Player"));
        assertTrue(injected.has("net/minecraft/world/entity/decoration/ArmorStand"));
        assertEquals("com/example/HasCustomName",
                injected.getAsJsonArray("net/minecraft/world/entity/player/Player").get(0).getAsString());
    }

    @Test
    void minecraftDependencyMaskedToWildcardPatch() {
        String out = patcher.patch(null, ctx().minecraftVersion("26.1.2").build()).manifestContent();
        JsonObject root = parse(out);
        JsonArray depends = root.getAsJsonObject("quilt_loader").getAsJsonArray("depends");
        JsonObject mc = findDependsEntry(depends, "minecraft");
        assertNotNull(mc, "depends array should carry a minecraft entry");
        assertEquals("26.1.*", mc.get("versions").getAsString());
    }

    @Test
    void existingMinecraftDependencyPreserved() {
        String source = """
                {
                  "quilt_loader": {
                    "depends": [
                      {"id": "minecraft", "versions": "26.1.5"}
                    ]
                  }
                }
                """;
        String out = patcher.patch(source, ctx().minecraftVersion("26.1.2").build()).manifestContent();
        JsonObject root = parse(out);
        JsonArray depends = root.getAsJsonObject("quilt_loader").getAsJsonArray("depends");
        JsonObject mc = findDependsEntry(depends, "minecraft");
        assertNotNull(mc);
        assertEquals("26.1.5", mc.get("versions").getAsString(),
                "existing user-set minecraft depends preserved verbatim");
    }

    @Test
    void quiltLoaderDependencyAddedFromLoaderVersion() {
        String out = patcher.patch(null, ctx().loaderVersion("0.18.5").build()).manifestContent();
        JsonObject root = parse(out);
        JsonArray depends = root.getAsJsonObject("quilt_loader").getAsJsonArray("depends");
        JsonObject ql = findDependsEntry(depends, "quilt_loader");
        assertNotNull(ql, "depends array should carry a quilt_loader entry");
        assertEquals(">=0.18.5", ql.get("versions").getAsString());
    }

    @Test
    void existingQuiltLoaderDependencyShortFormPreserved() {
        // Quilt depends array also accepts a bare-string short form: "modid".
        // The dedupe should respect that form.
        String source = """
                {
                  "quilt_loader": {
                    "depends": ["quilt_loader"]
                  }
                }
                """;
        String out = patcher.patch(source, ctx().loaderVersion("0.18.5").build()).manifestContent();
        JsonObject root = parse(out);
        JsonArray depends = root.getAsJsonObject("quilt_loader").getAsJsonArray("depends");
        // No new object-form entry should have been appended.
        int qlCount = 0;
        for (JsonElement el : depends) {
            if (el.isJsonPrimitive() && "quilt_loader".equals(el.getAsString())) qlCount++;
            if (el.isJsonObject() && el.getAsJsonObject().has("id")
                    && "quilt_loader".equals(el.getAsJsonObject().get("id").getAsString())) qlCount++;
        }
        assertEquals(1, qlCount, "Quilt_loader dep should not be duplicated: " + out);
    }

    @Test
    void quiltedFabricApiDependencyAddedWhenFabricVersionSet() {
        String out = patcher.patch(null, ctx().fabricApiVersion("0.100.0").build()).manifestContent();
        JsonObject root = parse(out);
        JsonArray depends = root.getAsJsonObject("quilt_loader").getAsJsonArray("depends");
        JsonObject qfapi = findDependsEntry(depends, "quilted_fabric_api");
        assertNotNull(qfapi, "depends array should carry a quilted_fabric_api entry when fabric_version is set");
        assertEquals("*", qfapi.get("versions").getAsString());
    }

    @Test
    void quiltedFabricApiDependencyOmittedWhenFabricVersionUnset() {
        String out = patcher.patch(null, ctx().fabricApiVersion(null).build()).manifestContent();
        JsonObject root = parse(out);
        JsonArray depends = root.getAsJsonObject("quilt_loader").getAsJsonArray("depends");
        assertEquals(null, findDependsEntry(depends, "quilted_fabric_api"));
    }

    @Test
    void accessWidenerFieldEmittedWhenPathProvided() {
        String out = patcher.patch(null, ctx()
                .accessTransformsPath("testmod.classtweaker").build()).manifestContent();
        JsonObject root = parse(out);
        // Quilt uses snake_case access_widener at the top level.
        assertEquals("testmod.classtweaker", root.get("access_widener").getAsString());
    }

    @Test
    void accessWidenerFieldOmittedWhenPathAbsent() {
        String out = patcher.patch(null, ctx().build()).manifestContent();
        JsonObject root = parse(out);
        assertFalse(root.has("access_widener"),
                "access_widener field omitted when no class-tweaker path: " + out);
    }

    @Test
    void existingAccessWidenerPreserved() {
        String source = """
                {
                  "schema_version": 1,
                  "quilt_loader": {"id": "testmod"},
                  "access_widener": "custom.classtweaker"
                }
                """;
        String out = patcher.patch(source, ctx()
                .accessTransformsPath("testmod.classtweaker").build()).manifestContent();
        JsonObject root = parse(out);
        assertEquals("custom.classtweaker", root.get("access_widener").getAsString());
    }

    @Test
    void dslDescriptionSeedsManifestDescriptionWhenSourceLacksIt() {
        String out = patcher.patch(null, ctx()
                .description("A delightful test mod.").build()).manifestContent();
        JsonObject root = parse(out);
        String desc = root.getAsJsonObject("quilt_loader")
                .getAsJsonObject("metadata").get("description").getAsString();
        assertEquals("A delightful test mod. Built with Allay v0.1.0-SNAPSHOT.", desc);
    }

    @Test
    void authoredDescriptionWinsOverDslSeed() {
        String source = """
                {
                  "quilt_loader": {"metadata": {"description": "Authored value."}}
                }
                """;
        String out = patcher.patch(source, ctx()
                .description("DSL fallback.").build()).manifestContent();
        JsonObject root = parse(out);
        String desc = root.getAsJsonObject("quilt_loader")
                .getAsJsonObject("metadata").get("description").getAsString();
        assertEquals("Authored value. Built with Allay v0.1.0-SNAPSHOT.", desc);
    }

    @Test
    void dslAuthorsEmittedAsContributorsWithAuthorRole() {
        String out = patcher.patch(null, ctx()
                .authors(List.of("Alice", "Bob")).build()).manifestContent();
        JsonObject root = parse(out);
        JsonObject contributors = root.getAsJsonObject("quilt_loader")
                .getAsJsonObject("metadata").getAsJsonObject("contributors");
        assertEquals("Author", contributors.get("Alice").getAsString());
        assertEquals("Author", contributors.get("Bob").getAsString());
    }

    @Test
    void dslAuthorsOmittedWhenAuthoredManifestAlreadyHasContributors() {
        String source = """
                {
                  "quilt_loader": {
                    "metadata": {
                      "contributors": {"Custom": "Maintainer"}
                    }
                  }
                }
                """;
        String out = patcher.patch(source, ctx()
                .authors(List.of("DSL Author")).build()).manifestContent();
        JsonObject root = parse(out);
        JsonObject contributors = root.getAsJsonObject("quilt_loader")
                .getAsJsonObject("metadata").getAsJsonObject("contributors");
        assertEquals(1, contributors.size());
        assertEquals("Maintainer", contributors.get("Custom").getAsString());
        assertFalse(contributors.has("DSL Author"));
    }

    @Test
    void dslRepositoryWrittenUnderMetadataContactSources() {
        String out = patcher.patch(null, ctx()
                .repository("https://github.com/example/testmod").build()).manifestContent();
        JsonObject root = parse(out);
        JsonObject contact = root.getAsJsonObject("quilt_loader")
                .getAsJsonObject("metadata").getAsJsonObject("contact");
        assertEquals("https://github.com/example/testmod",
                contact.get("sources").getAsString());
    }

    @Test
    void dslRepositoryPreservesExistingContactSiblings() {
        String source = """
                {
                  "quilt_loader": {
                    "metadata": {
                      "contact": {"homepage": "https://example.com", "issues": "https://example.com/issues"}
                    }
                  }
                }
                """;
        String out = patcher.patch(source, ctx()
                .repository("https://github.com/example/testmod").build()).manifestContent();
        JsonObject root = parse(out);
        JsonObject contact = root.getAsJsonObject("quilt_loader")
                .getAsJsonObject("metadata").getAsJsonObject("contact");
        assertEquals("https://example.com", contact.get("homepage").getAsString());
        assertEquals("https://example.com/issues", contact.get("issues").getAsString());
        assertEquals("https://github.com/example/testmod",
                contact.get("sources").getAsString());
    }

    @Test
    void authoredContactSourcesWinsOverDsl() {
        String source = """
                {
                  "quilt_loader": {
                    "metadata": {
                      "contact": {"sources": "https://authored.example/repo"}
                    }
                  }
                }
                """;
        String out = patcher.patch(source, ctx()
                .repository("https://dsl.example/repo").build()).manifestContent();
        JsonObject root = parse(out);
        JsonObject contact = root.getAsJsonObject("quilt_loader")
                .getAsJsonObject("metadata").getAsJsonObject("contact");
        assertEquals("https://authored.example/repo",
                contact.get("sources").getAsString());
    }

    @Test
    void unmatchedTokensLeftInPlaceInUserStrings() {
        String source = """
                {
                  "quilt_loader": {
                    "metadata": {
                      "name": "${unknownToken}"
                    }
                  }
                }
                """;
        String out = patcher.patch(source, ctx().build()).manifestContent();
        JsonObject root = parse(out);
        assertEquals("${unknownToken}", root.getAsJsonObject("quilt_loader")
                .getAsJsonObject("metadata").get("name").getAsString());
    }

    private static JsonObject parse(String json) {
        JsonElement el = JsonParser.parseString(json);
        return el.getAsJsonObject();
    }

    private static boolean rendersContains(String json, String needle) {
        return json.contains("\"" + needle + "\"");
    }

    private static JsonObject findDependsEntry(JsonArray depends, String id) {
        for (JsonElement el : depends) {
            if (el.isJsonObject() && el.getAsJsonObject().has("id")
                    && id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        return null;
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
        String loaderVersion = "0.18.5";
        String allayVersion = "0.1.0-SNAPSHOT";
        String fabricApiVersion = null;
        ScanResult scanResult = ScanResult.empty();
        List<String> mixinConfigFilenames = List.of();
        String accessTransformsPath = null;
        String description = null;
        List<String> authors = List.of();
        String repository = null;

        CtxBuilder scanResult(ScanResult s) { this.scanResult = s; return this; }
        CtxBuilder mixinConfigFilenames(List<String> f) { this.mixinConfigFilenames = f; return this; }
        CtxBuilder minecraftVersion(String mc) { this.minecraftVersion = mc; return this; }
        CtxBuilder loaderVersion(String lv) { this.loaderVersion = lv; return this; }
        CtxBuilder fabricApiVersion(String v) { this.fabricApiVersion = v; return this; }
        CtxBuilder accessTransformsPath(String p) { this.accessTransformsPath = p; return this; }
        CtxBuilder description(String d) { this.description = d; return this; }
        CtxBuilder authors(List<String> a) { this.authors = a; return this; }
        CtxBuilder repository(String r) { this.repository = r; return this; }

        PatchContext build() {
            return new PatchContext(
                    groupId, modId, modVersion,
                    modVersion + "+" + minecraftVersion,
                    minecraftVersion, loaderVersion, allayVersion,
                    fabricApiVersion, scanResult, mixinConfigFilenames,
                    accessTransformsPath, description, authors, repository);
        }
    }
}
