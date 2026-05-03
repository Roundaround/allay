package me.roundaround.allay.resources;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlFormat;
import me.roundaround.allay.annotations.ScanResult;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TomlManifestPatcherTest {

    private final TomlManifestPatcher neoforge = new TomlManifestPatcher("neoforge");
    private final TomlManifestPatcher forge = new TomlManifestPatcher("forge");

    @Test
    void emptySourceProducesValidStubWithDefaults() {
        String out = neoforge.patch(null, ctx().build());
        Config parsed = parseToml(out);

        assertEquals("javafml", parsed.get("modLoader"));
        assertEquals("[0.16.0,)", parsed.get("loaderVersion"));

        List<Config> mods = parsed.get("mods");
        assertNotNull(mods);
        assertEquals(1, mods.size());
        Config modEntry = mods.get(0);
        assertEquals("testmod", modEntry.get("modId"),
                "${modId} expanded to context.modId() in the rendered output");
        assertEquals("0.1.0+26.1", modEntry.get("version"));
        assertEquals("testmod", modEntry.get("displayName"));
        assertEquals("icon.png", modEntry.get("logoFile"));
        assertEquals("Built with Allay v0.1.0-SNAPSHOT.", modEntry.get("description"));
    }

    @Test
    void existingTopLevelAndModsKeysPreserved() {
        String source = """
                modLoader = "lowcodefml"
                loaderVersion = "[20.0,)"
                license = "Apache-2.0"

                [[mods]]
                modId = "custommod"
                version = "9.9.9"
                displayName = "Custom Mod"
                logoFile = "logo.png"
                description = "Original."
                """;
        String out = neoforge.patch(source, ctx().build());
        Config parsed = parseToml(out);
        assertEquals("lowcodefml", parsed.get("modLoader"));
        assertEquals("[20.0,)", parsed.get("loaderVersion"));
        assertEquals("Apache-2.0", parsed.get("license"));

        Config modEntry = ((List<Config>) parsed.get("mods")).get(0);
        assertEquals("custommod", modEntry.get("modId"));
        assertEquals("9.9.9", modEntry.get("version"));
        assertEquals("Custom Mod", modEntry.get("displayName"));
        assertEquals("logo.png", modEntry.get("logoFile"));
        assertEquals("Original. Built with Allay v0.1.0-SNAPSHOT.", modEntry.get("description"));
    }

    @Test
    void footerNotDuplicatedOnSecondPatch() {
        String firstPass = neoforge.patch(null, ctx().build());
        String secondPass = neoforge.patch(firstPass, ctx().build());

        Config parsed = parseToml(secondPass);
        Config modEntry = ((List<Config>) parsed.get("mods")).get(0);
        String description = modEntry.get("description");
        int count = 0;
        int idx = 0;
        while ((idx = description.indexOf("Built with Allay", idx)) >= 0) {
            count++;
            idx++;
        }
        assertEquals(1, count, "Footer not duplicated. description=" + description);
    }

    @Test
    void mixinConfigsEmittedAsArrayOfTablesSortedAndDeduped() {
        String source = """
                [[mixins]]
                config = "existing.mixins.json"
                """;
        String out = neoforge.patch(source,
                ctx().mixinConfigFilenames(List.of("zeta.mixins.json", "alpha.mixins.json", "existing.mixins.json")).build());
        Config parsed = parseToml(out);
        List<Config> mixins = parsed.get("mixins");
        assertNotNull(mixins);
        assertEquals(3, mixins.size(), "existing entry deduped against discovered match");
        assertEquals("alpha.mixins.json", mixins.get(0).get("config"));
        assertEquals("existing.mixins.json", mixins.get(1).get("config"));
        assertEquals("zeta.mixins.json", mixins.get(2).get("config"));
    }

    @Test
    void neoforgeAndMinecraftDependenciesAddedWhenMissing() {
        String out = neoforge.patch(null, ctx().build());
        Config parsed = parseToml(out);
        List<Config> deps = parsed.get(List.of("dependencies", "testmod"));
        assertNotNull(deps);
        assertEquals(2, deps.size());
        Config first = deps.get(0);
        assertEquals("neoforge", first.get("modId"));
        assertEquals("required", first.get("type"));
        assertEquals("[0.16.0,)", first.get("versionRange"));
        assertEquals("NONE", first.get("ordering"));
        assertEquals("BOTH", first.get("side"));
        Config second = deps.get(1);
        assertEquals("minecraft", second.get("modId"));
        assertEquals("[26.1,)", second.get("versionRange"));
    }

    @Test
    void forgeUsesForgeDependencyId() {
        String out = forge.patch(null, ctx().build());
        Config parsed = parseToml(out);
        List<Config> deps = parsed.get(List.of("dependencies", "testmod"));
        assertEquals("forge", deps.get(0).get("modId"));
    }

    @Test
    void existingLoaderDependencyPreserved() {
        String source = """
                [[dependencies.testmod]]
                modId = "neoforge"
                type = "required"
                versionRange = "[20.0,99)"
                ordering = "NONE"
                side = "BOTH"
                """;
        String out = neoforge.patch(source, ctx().build());
        Config parsed = parseToml(out);
        List<Config> deps = parsed.get(List.of("dependencies", "testmod"));
        // Existing neoforge dep kept verbatim; only minecraft added.
        Config nf = deps.get(0);
        assertEquals("neoforge", nf.get("modId"));
        assertEquals("[20.0,99)", nf.get("versionRange"),
                "user-set neoforge versionRange preserved");
        assertEquals("minecraft", deps.get(1).get("modId"));
    }

    @Test
    void scanResultEntrypointsAreSilentlyIgnored() {
        // Allay's @Entrypoint annotation has no analog in NeoForge/Forge manifests;
        // those loaders use @Mod-annotated classes discovered by FML at runtime.
        // The patcher must not invent a fabric-style "entrypoints" section.
        Map<String, List<String>> entrypoints = Map.of(
                "main", List.of("com.example.MyMod"),
                "client", List.of("com.example.MyModClient"));
        ScanResult scan = new ScanResult(entrypoints, Map.of(), Map.of());
        String out = neoforge.patch(null, ctx().scanResult(scan).build());
        assertFalse(out.contains("entrypoints"),
                "TOML output must not have an 'entrypoints' section: " + out);
    }

    @Test
    void unmatchedTokensLeftInPlace() {
        String source = """
                [[mods]]
                modId = "testmod"
                displayName = "${unknownToken}"
                """;
        String out = neoforge.patch(source, ctx().build());
        Config parsed = parseToml(out);
        Config modEntry = ((List<Config>) parsed.get("mods")).get(0);
        assertEquals("${unknownToken}", modEntry.get("displayName"));
    }

    @Test
    void renderedOutputContainsArrayOfTablesSyntax() {
        // Sanity check: TOML rendering produces [[mods]], [[mixins]], [[dependencies.testmod]]
        // markers that the loaders' own parsers will recognize. Doesn't substitute for
        // real-loader integration testing but catches "we accidentally rendered as inline
        // tables instead of arrays".
        String out = neoforge.patch(null,
                ctx().mixinConfigFilenames(List.of("a.mixins.json")).build());
        assertTrue(out.contains("[[mods]]"),
                "Rendered output uses [[mods]] array-of-tables syntax: " + out);
        assertTrue(out.contains("[[mixins]]"),
                "Rendered output uses [[mixins]] array-of-tables syntax: " + out);
        assertTrue(out.contains("[[dependencies.testmod]]"),
                "Rendered output uses [[dependencies.testmod]] array-of-tables syntax: " + out);
    }

    private static Config parseToml(String content) {
        return TomlFormat.instance().createParser().parse(new StringReader(content));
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

        CtxBuilder scanResult(ScanResult s) { this.scanResult = s; return this; }
        CtxBuilder mixinConfigFilenames(List<String> f) { this.mixinConfigFilenames = f; return this; }

        PatchContext build() {
            return new PatchContext(
                    groupId, modId, modVersion,
                    modVersion + "+" + minecraftVersion,
                    minecraftVersion, loaderVersion, allayVersion,
                    fabricApiVersion, scanResult, mixinConfigFilenames);
        }
    }
}
