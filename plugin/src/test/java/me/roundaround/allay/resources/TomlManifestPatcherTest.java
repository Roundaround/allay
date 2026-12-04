package me.roundaround.allay.resources;

import me.roundaround.allay.annotations.ScanResult;
import me.roundaround.allay.util.toml.TomlDocument;
import me.roundaround.allay.util.toml.TomlTable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("unchecked")
class TomlManifestPatcherTest {

    private final TomlManifestPatcher neoforge = new TomlManifestPatcher("neoforge");
    private final TomlManifestPatcher forge = new TomlManifestPatcher("forge");

    @Test
    void emptySourceProducesValidStubWithDefaults() {
        String out = neoforge.patch(null, ctx().build()).manifestContent();
        TomlDocument parsed = parseToml(out);

        assertEquals("javafml", parsed.get("modLoader"));
        assertEquals("[1,)", parsed.get("loaderVersion"));

        List<TomlTable> mods = (List<TomlTable>) parsed.get("mods");
        assertNotNull(mods);
        assertEquals(1, mods.size());
        TomlTable modEntry = mods.get(0);
        assertEquals("testmod", modEntry.get("modId"),
                "${modId} expanded to context.modId() in the rendered output");
        assertEquals("0.1.0+26.1", modEntry.get("version"));
        assertEquals("testmod", modEntry.get("displayName"));
        assertEquals("assets/testmod/icon.png", modEntry.get("logoFile"));
        assertEquals("assets/testmod/icon.png", modEntry.get("iconFile"));
        assertEquals("Built with Allay v0.1.0.", modEntry.get("description"));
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
        String out = neoforge.patch(source, ctx().build()).manifestContent();
        TomlDocument parsed = parseToml(out);
        assertEquals("lowcodefml", parsed.get("modLoader"));
        assertEquals("[20.0,)", parsed.get("loaderVersion"));
        assertEquals("Apache-2.0", parsed.get("license"));

        TomlTable modEntry = ((List<TomlTable>) parsed.get("mods")).get(0);
        assertEquals("custommod", modEntry.get("modId"));
        assertEquals("9.9.9", modEntry.get("version"));
        assertEquals("Custom Mod", modEntry.get("displayName"));
        assertEquals("logo.png", modEntry.get("logoFile"));
        assertEquals("Original.\nBuilt with Allay v0.1.0.", modEntry.get("description"));
    }

    @Test
    void footerNotDuplicatedOnSecondPatch() {
        String firstPass = neoforge.patch(null, ctx().build()).manifestContent();
        String secondPass = neoforge.patch(firstPass, ctx().build()).manifestContent();

        TomlDocument parsed = parseToml(secondPass);
        TomlTable modEntry = ((List<TomlTable>) parsed.get("mods")).get(0);
        String description = (String) modEntry.get("description");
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
                ctx().mixinConfigFilenames(List.of("zeta.mixins.json", "alpha.mixins.json", "existing.mixins.json")).build()).manifestContent();
        TomlDocument parsed = parseToml(out);
        List<TomlTable> mixins = (List<TomlTable>) parsed.get("mixins");
        assertNotNull(mixins);
        assertEquals(3, mixins.size(), "existing entry deduped against discovered match");
        assertEquals("alpha.mixins.json", mixins.get(0).get("config"));
        assertEquals("existing.mixins.json", mixins.get(1).get("config"));
        assertEquals("zeta.mixins.json", mixins.get(2).get("config"));
    }

    @Test
    void neoforgeAndMinecraftDependenciesAddedWhenMissing() {
        String out = neoforge.patch(null, ctx().build()).manifestContent();
        TomlDocument parsed = parseToml(out);
        List<TomlTable> deps = (List<TomlTable>) parsed.get(List.of("dependencies", "testmod"));
        assertNotNull(deps);
        assertEquals(2, deps.size());
        TomlTable first = deps.get(0);
        assertEquals("neoforge", first.get("modId"));
        assertEquals("required", first.get("type"));
        assertEquals("[0.16,)", first.get("versionRange"));
        assertEquals("NONE", first.get("ordering"));
        assertEquals("BOTH", first.get("side"));
        TomlTable second = deps.get(1);
        assertEquals("minecraft", second.get("modId"));
        // Bounded to the 26.1 minor line, matching what the Fabric patcher
        // emits as "26.1.*". An open "[26.1,)" would let this jar load on
        // 26.2 and crash there.
        assertEquals("[26.1,26.2)", second.get("versionRange"));
    }

    @Test
    void minecraftDependencyIsBoundedToItsMinorLine() {
        assertEquals("[26.1,26.2)", TomlManifestPatcher.deriveMinecraftVersionRange("26.1"));
        assertEquals("[26.2,26.3)", TomlManifestPatcher.deriveMinecraftVersionRange("26.2"));
        // Patch releases share their minor's compatibility line, exactly as
        // Fabric's "26.1.*" accepts 26.1.0 through 26.1.n.
        assertEquals("[26.1,26.2)", TomlManifestPatcher.deriveMinecraftVersionRange("26.1.2"));
        // Minor rollover into the next major-ish segment stays arithmetic;
        // MC has no semantic major boundary these ranges could straddle.
        assertEquals("[26.9,26.10)", TomlManifestPatcher.deriveMinecraftVersionRange("26.9"));
    }

    @Test
    void unboundableVersionsFallBackToAnOpenRange() {
        // Snapshot ids have no numeric minor to increment. An open range is
        // wrong-ish but honest; inventing a bound would be worse.
        assertEquals("[26w14a,)", TomlManifestPatcher.deriveMinecraftVersionRange("26w14a"));
        assertEquals("[0,)", TomlManifestPatcher.deriveMinecraftVersionRange(null));
    }

    @Test
    void forgeUsesForgeDependencyId() {
        String out = forge.patch(null, ctx().build()).manifestContent();
        TomlDocument parsed = parseToml(out);
        List<TomlTable> deps = (List<TomlTable>) parsed.get(List.of("dependencies", "testmod"));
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
        String out = neoforge.patch(source, ctx().build()).manifestContent();
        TomlDocument parsed = parseToml(out);
        List<TomlTable> deps = (List<TomlTable>) parsed.get(List.of("dependencies", "testmod"));
        // Existing neoforge dep kept verbatim; only minecraft added.
        TomlTable nf = deps.get(0);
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
        ScanResult scan = new ScanResult(entrypoints, Map.of(), Map.of(), validMod());
        String out = neoforge.patch(null, ctx().scanResult(scan).build()).manifestContent();
        assertFalse(out.contains("entrypoints"),
                "TOML output must not have an 'entrypoints' section: " + out);
    }

    @Test
    void missingModAnnotationFailsWithActionableMessage() {
        // FML discovers mod entry points by class scan, not by manifest
        // registration — a build with zero @Mod classes wouldn't produce a
        // loadable JAR, so the patcher must surface the problem at build time.
        ScanResult scan = new ScanResult(Map.of(), Map.of(), Map.of(), Map.of());
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> neoforge.patch(null, ctx().scanResult(scan).build()));
        assertTrue(ex.getMessage().contains("no @Mod-annotated class"),
                "Failure cites the missing annotation: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("@Mod(\"testmod\")"),
                "Failure suggests the exact annotation to add, with the configured mod_id: " + ex.getMessage());
    }

    @Test
    void multipleModAnnotationsFail() {
        ScanResult scan = new ScanResult(Map.of(), Map.of(), Map.of(),
                Map.of("com.example.A", "testmod", "com.example.B", "testmod"));
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> neoforge.patch(null, ctx().scanResult(scan).build()));
        assertTrue(ex.getMessage().contains("multiple @Mod-annotated classes"),
                "Failure cites the multiplicity: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("com.example.A")
                        && ex.getMessage().contains("com.example.B"),
                "Failure names every offending class: " + ex.getMessage());
    }

    @Test
    void modAnnotationValueMismatchFails() {
        ScanResult scan = new ScanResult(Map.of(), Map.of(), Map.of(),
                Map.of("com.example.MyMod", "wrongid"));
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> neoforge.patch(null, ctx().scanResult(scan).build()));
        assertTrue(ex.getMessage().contains("\"wrongid\""),
                "Failure cites the declared value: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("\"testmod\""),
                "Failure cites the configured mod_id: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("com.example.MyMod"),
                "Failure names the offending class: " + ex.getMessage());
    }

    @Test
    void forgePatcherEnforcesModAnnotationToo() {
        // Same validation contract on Forge.
        ScanResult scan = new ScanResult(Map.of(), Map.of(), Map.of(), Map.of());
        assertThrows(IllegalStateException.class,
                () -> forge.patch(null, ctx().scanResult(scan).build()));
    }

    @Test
    void injectedInterfacesEmitTomlKeyAndJsonSidecar() {
        // NeoForge / Forge ship the injection map as a sidecar JSON file
        // referenced from the [[mods]] entry's `interfaceInjections` key.
        Map<String, List<String>> injected = Map.of(
                "com.example.testmod.Mountable",
                List.of("net.minecraft.entity.Entity"));
        ScanResult scan = new ScanResult(Map.of(), Map.of(), injected, validMod());
        ManifestPatcher.PatchResult result = neoforge.patch(null, ctx().scanResult(scan).build());

        // Manifest gains the interfaceInjections key on [[mods]] pointing at
        // the conventional sidecar path.
        TomlDocument parsed = parseToml(result.manifestContent());
        TomlTable modEntry = ((List<TomlTable>) parsed.get("mods")).get(0);
        assertEquals(TomlManifestPatcher.INTERFACE_INJECTIONS_SIDECAR_PATH,
                modEntry.get("interfaceInjections"),
                "interfaceInjections key set to conventional sidecar path");

        // One sidecar requested at that path.
        assertEquals(1, result.sidecars().size());
        ManifestPatcher.SidecarFile sidecar = result.sidecars().get(0);
        assertEquals(TomlManifestPatcher.INTERFACE_INJECTIONS_SIDECAR_PATH,
                sidecar.relativePath());
        // JSON has the inverted, slashed shape.
        assertTrue(sidecar.content().contains("\"net/minecraft/entity/Entity\""),
                "Target keyed by slashed FQN: " + sidecar.content());
        assertTrue(sidecar.content().contains("\"com/example/testmod/Mountable\""),
                "Interface listed under target: " + sidecar.content());
    }

    @Test
    void noInjectedInterfacesProducesNoSidecarsAndNoManifestKey() {
        ManifestPatcher.PatchResult result = neoforge.patch(null, ctx().build());
        TomlDocument parsed = parseToml(result.manifestContent());
        TomlTable modEntry = ((List<TomlTable>) parsed.get("mods")).get(0);
        assertNull(modEntry.get("interfaceInjections"),
                "No key when scanner found no injected interfaces");
        assertTrue(result.sidecars().isEmpty(),
                "No sidecar files requested");
    }

    @Test
    void forgePatcherEmitsSameSidecarMechanism() {
        // Forge inherits the same TOML schema. Verifies our shared
        // patcher behavior covers both loaders symmetrically.
        Map<String, List<String>> injected = Map.of(
                "com.example.testmod.Mountable",
                List.of("net.minecraft.entity.Entity"));
        ScanResult scan = new ScanResult(Map.of(), Map.of(), injected, validMod());
        ManifestPatcher.PatchResult result = forge.patch(null, ctx().scanResult(scan).build());
        assertEquals(1, result.sidecars().size());
        TomlDocument parsed = parseToml(result.manifestContent());
        TomlTable modEntry = ((List<TomlTable>) parsed.get("mods")).get(0);
        assertEquals(TomlManifestPatcher.INTERFACE_INJECTIONS_SIDECAR_PATH,
                modEntry.get("interfaceInjections"));
    }

    @Test
    void unmatchedTokensLeftInPlace() {
        String source = """
                [[mods]]
                modId = "testmod"
                displayName = "${unknownToken}"
                """;
        String out = neoforge.patch(source, ctx().build()).manifestContent();
        TomlDocument parsed = parseToml(out);
        TomlTable modEntry = ((List<TomlTable>) parsed.get("mods")).get(0);
        assertEquals("${unknownToken}", modEntry.get("displayName"));
    }

    @Test
    void accessTransformersArrayEmittedWhenPathProvided() {
        // NeoForge/Forge step 3: a root-level
        // [[accessTransformers]] file = "..." array (sibling of [[mods]],
        // not nested under it — that's the NeoForge/Forge schema shape).
        String out = neoforge.patch(null, ctx()
                .accessTransformsPath("META-INF/accesstransformer.cfg").build()).manifestContent();
        assertTrue(out.contains("[[accessTransformers]]"),
                "Rendered output contains [[accessTransformers]] table: " + out);

        TomlDocument parsed = parseToml(out);
        List<TomlTable> ats = (List<TomlTable>) parsed.get("accessTransformers");
        assertEquals(1, ats.size(), "Single accessTransformers entry emitted");
        assertEquals("META-INF/accesstransformer.cfg", ats.get(0).get("file"));
    }

    @Test
    void accessTransformersArrayOmittedWhenPathAbsent() {
        String out = neoforge.patch(null, ctx().build()).manifestContent();
        assertFalse(out.contains("[[accessTransformers]]"),
                "[[accessTransformers]] omitted when no AW/AT path: " + out);
    }

    @Test
    void existingAccessTransformersEntryPreservedAndNotDuplicated() {
        // Consumer manually declared the same path — patcher leaves it
        // alone (no duplicate entry).
        String source = """
                modLoader = "javafml"
                loaderVersion = "[1,)"
                [[mods]]
                modId = "testmod"
                [[accessTransformers]]
                file = "META-INF/accesstransformer.cfg"
                """;
        String out = neoforge.patch(source, ctx()
                .accessTransformsPath("META-INF/accesstransformer.cfg").build()).manifestContent();
        TomlDocument parsed = parseToml(out);
        List<TomlTable> ats = (List<TomlTable>) parsed.get("accessTransformers");
        assertEquals(1, ats.size(),
                "Patcher doesn't duplicate when consumer already declared the entry");
        assertEquals("META-INF/accesstransformer.cfg", ats.get(0).get("file"));
    }

    @Test
    void forgePatcherEmitsAccessTransformersAsStringArray() {
        // Forge (FML 62.x / MC 26.1+) reads `accessTransformers` as a
        // top-level array of path STRINGS — ModFile.identifyMods casts the
        // value to java.util.List and each element to java.lang.String. A
        // single [accessTransformers] table (a map) or NeoForge's
        // [[accessTransformers]] array of {file=...} tables both crash Forge
        // mod discovery with a ClassCastException. NeoForge uses the
        // array-of-tables form; see the NeoForge test above.
        String out = forge.patch(null, ctx()
                .accessTransformsPath("META-INF/accesstransformer.cfg").build()).manifestContent();
        assertTrue(out.contains("accessTransformers = [\"META-INF/accesstransformer.cfg\"]"),
                "Rendered output contains top-level accessTransformers string array: " + out);
        assertFalse(out.contains("[accessTransformers]"),
                "Forge must not emit an [accessTransformers] table header: " + out);

        TomlDocument parsed = parseToml(out);
        Object ats = parsed.get("accessTransformers");
        assertInstanceOf(List.class, ats);
        List<?> list = (List<?>) ats;
        assertEquals(1, list.size(), "Single accessTransformers path emitted");
        assertEquals("META-INF/accesstransformer.cfg", list.get(0));
    }

    @Test
    void dslDescriptionSeedsModsEntryDescriptionWhenSourceLacksIt() {
        // allay.description supplies [[mods]].description
        // when the consumer's neoforge.mods.toml doesn't carry one. Same
        // shape on Forge.
        String out = neoforge.patch(null, ctx()
                .description("A delightful test mod.").build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);
        assertEquals("A delightful test mod.\nBuilt with Allay v0.1.0.",
                modEntry.get("description"));
    }

    @Test
    void authoredDescriptionWinsOverDslSeed() {
        String source = """
                [[mods]]
                modId = "testmod"
                description = "Authored value."
                """;
        String out = neoforge.patch(source, ctx()
                .description("DSL fallback.").build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);
        assertEquals("Authored value.\nBuilt with Allay v0.1.0.",
                modEntry.get("description"));
    }

    @Test
    void dslAuthorsJoinedWithCommaIntoSingleString() {
        // NeoForge / Forge's TOML schema stores [[mods]].authors as a
        // single string (unlike Fabric's array), so Allay joins the
        // ListProperty with ", ".
        String out = neoforge.patch(null, ctx()
                .authors(List.of("Alice", "Bob", "Carol")).build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);
        assertEquals("Alice, Bob, Carol", modEntry.get("authors"));
    }

    @Test
    void authoredAuthorsFieldPreservedAgainstDsl() {
        String source = """
                [[mods]]
                modId = "testmod"
                authors = "Authored Author"
                """;
        String out = forge.patch(source, ctx()
                .authors(List.of("DSL Author")).build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);
        assertEquals("Authored Author", modEntry.get("authors"));
    }

    @Test
    void dslRepositoryWrittenAsSourceURL() {
        String out = neoforge.patch(null, ctx()
                .repository("https://github.com/example/testmod").build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);
        assertEquals("https://github.com/example/testmod",
                modEntry.get("sourceURL"));
    }

    @Test
    void authoredSourceURLPreservedAgainstDsl() {
        String source = """
                [[mods]]
                modId = "testmod"
                sourceURL = "https://authored.example/repo"
                """;
        String out = neoforge.patch(source, ctx()
                .repository("https://dsl.example/repo").build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);
        assertEquals("https://authored.example/repo",
                modEntry.get("sourceURL"));
    }

    @Test
    void forgeUsesIdenticalDescriptionAuthorsRepositoryShape() {
        // Sanity check: NeoForge and Forge variants share the same TOML
        // schema for these three fields, so the Forge patcher emits the
        // same keys.
        String out = forge.patch(null, ctx()
                .description("Forge build.")
                .authors(List.of("Author"))
                .repository("https://forge.example/repo").build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);
        assertEquals("Forge build.\nBuilt with Allay v0.1.0.",
                modEntry.get("description"));
        assertEquals("Author", modEntry.get("authors"));
        assertEquals("https://forge.example/repo", modEntry.get("sourceURL"));
    }

    @Test
    void renderedOutputContainsArrayOfTablesSyntax() {
        // Sanity check: TOML rendering produces [[mods]], [[mixins]], [[dependencies.testmod]]
        // markers that the loaders' own parsers will recognize. Doesn't substitute for
        // real-loader integration testing but catches "we accidentally rendered as inline
        // tables instead of arrays".
        String out = neoforge.patch(null,
                ctx().mixinConfigFilenames(List.of("a.mixins.json")).build()).manifestContent();
        assertTrue(out.contains("[[mods]]"),
                "Rendered output uses [[mods]] array-of-tables syntax: " + out);
        assertTrue(out.contains("[[mixins]]"),
                "Rendered output uses [[mixins]] array-of-tables syntax: " + out);
        assertTrue(out.contains("[[dependencies.testmod]]"),
                "Rendered output uses [[dependencies.testmod]] array-of-tables syntax: " + out);
    }

    @Test
    void forgeOmitsIconFile() {
        String out = forge.patch(null, ctx().build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);

        assertEquals("assets/testmod/icon.png", modEntry.get("logoFile"));
        assertFalse(modEntry.contains("iconFile"),
                "Forge's mod list has no iconFile key — only NeoForge gets one");
    }

    @Test
    void dslIconDrivesIconFileAndLogoFileFallsBackToIt() {
        String out = neoforge.patch(null,
                ctx().icon("assets/testmod/square.png").build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);

        assertEquals("assets/testmod/square.png", modEntry.get("iconFile"));
        assertEquals("assets/testmod/square.png", modEntry.get("logoFile"));
    }

    @Test
    void explicitLogoFileBannersWhileIconStaysSquare() {
        String out = neoforge.patch(null, ctx()
                .icon("assets/testmod/square.png")
                .logoFile("assets/testmod/banner.png")
                .build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);

        assertEquals("assets/testmod/banner.png", modEntry.get("logoFile"));
        assertEquals("assets/testmod/square.png", modEntry.get("iconFile"));
    }

    @Test
    void authoredIconFilePreservedAgainstDsl() {
        String source = """
                [[mods]]
                modId = "testmod"
                iconFile = "authored.png"
                """;
        String out = neoforge.patch(source,
                ctx().icon("assets/testmod/square.png").build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);

        assertEquals("authored.png", modEntry.get("iconFile"));
    }

    @Test
    void serverRequiredSideIgnoresServerVersionOnForge() {
        String out = forge.patch(null, ctx().requiredSide("server").build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);

        assertEquals("IGNORE_SERVER_VERSION", modEntry.get("displayTest"));
    }

    @Test
    void clientRequiredSideIgnoresAllVersionsOnForge() {
        String out = forge.patch(null, ctx().requiredSide("Client").build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);

        assertEquals("IGNORE_ALL_VERSION", modEntry.get("displayTest"));
    }

    @Test
    void bothOrUnsetRequiredSideLeavesForgeDefaultDisplayTest() {
        for (String side : new String[]{null, "both"}) {
            String out = forge.patch(null, ctx().requiredSide(side).build()).manifestContent();
            TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);

            assertFalse(modEntry.contains("displayTest"), "requiredSide " + side);
        }
    }

    @Test
    void neoforgeGetsNoDisplayTest() {
        String out = neoforge.patch(null, ctx().requiredSide("server").build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);

        assertFalse(modEntry.contains("displayTest"));
    }

    @Test
    void authoredDisplayTestWins() {
        String source = """
                [[mods]]
                modId = "testmod"
                displayTest = "NONE"
                """;
        String out = forge.patch(source, ctx().requiredSide("server").build()).manifestContent();
        TomlTable modEntry = ((List<TomlTable>) parseToml(out).get("mods")).get(0);

        assertEquals("NONE", modEntry.get("displayTest"));
    }

    @Test
    void unknownRequiredSideFailsOnEveryLoader() {
        for (TomlManifestPatcher patcher : new TomlManifestPatcher[]{neoforge, forge}) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> patcher.patch(null, ctx().requiredSide("servers").build()));
            assertTrue(e.getMessage().contains("\"servers\""), e.getMessage());
        }
    }

    private static TomlDocument parseToml(String content) {
        return TomlDocument.parse(content);
    }

    private static CtxBuilder ctx() {
        return new CtxBuilder();
    }

    /**
     * Default {@code @Mod} scan-finding for the {@code "testmod"} fixture.
     * Every test that doesn't explicitly exercise the missing/duplicate/
     * mismatch paths gets this baked into its scan result so the
     * validation check passes.
     */
    private static Map<String, String> validMod() {
        return Map.of("com.example.testmod.TestMod", "testmod");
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
        ScanResult scanResult = new ScanResult(Map.of(), Map.of(), Map.of(), validMod());
        List<String> mixinConfigFilenames = List.of();
        String accessTransformsPath = null;
        String description = null;
        List<String> authors = List.of();
        String repository = null;
        String icon = null;
        String logoFile = null;
        String requiredSide = null;

        CtxBuilder scanResult(ScanResult s) { this.scanResult = s; return this; }
        CtxBuilder mixinConfigFilenames(List<String> f) { this.mixinConfigFilenames = f; return this; }
        CtxBuilder accessTransformsPath(String p) { this.accessTransformsPath = p; return this; }
        CtxBuilder description(String d) { this.description = d; return this; }
        CtxBuilder authors(List<String> a) { this.authors = a; return this; }
        CtxBuilder repository(String r) { this.repository = r; return this; }
        CtxBuilder icon(String i) { this.icon = i; return this; }
        CtxBuilder logoFile(String l) { this.logoFile = l; return this; }
        CtxBuilder requiredSide(String s) { this.requiredSide = s; return this; }

        PatchContext build() {
            return new PatchContext(
                    groupId, modId, modVersion,
                    modVersion + "+" + minecraftVersion,
                    minecraftVersion, loaderVersion, allayVersion,
                    fabricApiVersion, scanResult, mixinConfigFilenames,
                    accessTransformsPath, null, null, description, authors,
                    repository, null, null, icon, logoFile, requiredSide, Map.of());
        }
    }
}
