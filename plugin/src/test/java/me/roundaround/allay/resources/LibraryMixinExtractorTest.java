package me.roundaround.allay.resources;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LibraryMixinExtractorTest {

    @TempDir
    Path tempDir;

    @Test
    void readsMixinFilenamesFromFabricJsonManifest() {
        String fabricManifest = """
                {
                  "schemaVersion": 1,
                  "id": "samplelib",
                  "mixins": [
                    "samplelib.core.mixins.json",
                    "samplelib.gui.mixins.json"
                  ]
                }
                """;

        List<String> filenames = LibraryMixinExtractor.readMixinFilenamesFromManifest(
                fabricManifest, "fabric");

        assertEquals(List.of("samplelib.core.mixins.json", "samplelib.gui.mixins.json"), filenames);
    }

    @Test
    void readsMixinFilenamesFromQuiltJsonManifest() {
        // Quilt uses the same JSON shape as Fabric for the mixins array.
        String quiltManifest = """
                {
                  "schemaVersion": 1,
                  "id": "samplelib",
                  "mixins": [
                    "samplelib.core.mixins.json"
                  ]
                }
                """;

        List<String> filenames = LibraryMixinExtractor.readMixinFilenamesFromManifest(
                quiltManifest, "quilt");
        assertEquals(List.of("samplelib.core.mixins.json"), filenames);
    }

    @Test
    void supportsFabricObjectFormMixinEntries() {
        // Fabric also accepts {"config": "...", "environment": "..."} in mixins[].
        String fabricManifest = """
                {
                  "schemaVersion": 1,
                  "id": "samplelib",
                  "mixins": [
                    {"config": "samplelib.client.mixins.json", "environment": "client"},
                    "samplelib.common.mixins.json"
                  ]
                }
                """;

        List<String> filenames = LibraryMixinExtractor.readMixinFilenamesFromManifest(
                fabricManifest, "fabric");
        assertEquals(List.of("samplelib.client.mixins.json", "samplelib.common.mixins.json"), filenames);
    }

    @Test
    void readsMixinFilenamesFromNeoforgeTomlManifest() {
        String tomlManifest = """
                modLoader = "javafml"
                loaderVersion = "[1,)"

                [[mods]]
                modId = "samplelib"
                version = "1.0.0"

                [[mixins]]
                config = "samplelib.core.mixins.json"

                [[mixins]]
                config = "samplelib.gui.mixins.json"
                """;

        List<String> filenames = LibraryMixinExtractor.readMixinFilenamesFromManifest(
                tomlManifest, "neoforge");
        assertEquals(List.of("samplelib.core.mixins.json", "samplelib.gui.mixins.json"), filenames);
    }

    @Test
    void readsMixinFilenamesFromForgeTomlManifest() {
        // Forge uses the same TOML schema for the [[mixins]] table.
        String tomlManifest = """
                modLoader = "javafml"
                loaderVersion = "[1,)"

                [[mods]]
                modId = "samplelib"
                version = "1.0.0"

                [[mixins]]
                config = "samplelib.core.mixins.json"
                """;

        List<String> filenames = LibraryMixinExtractor.readMixinFilenamesFromManifest(
                tomlManifest, "forge");
        assertEquals(List.of("samplelib.core.mixins.json"), filenames);
    }

    @Test
    void unknownLoaderReturnsEmpty() {
        // An unsupported loader id produces no mixins (rather than throwing —
        // the orchestrator already logged a warning when the loader's patcher
        // came back null).
        String anyManifest = "{\"mixins\": [\"foo.mixins.json\"]}";
        assertTrue(LibraryMixinExtractor.readMixinFilenamesFromManifest(anyManifest, "bogus").isEmpty());
    }

    @Test
    void rewritePackageRetargetsLibraryNamespaceToRelocatedNamespace() {
        String mixinConfig = """
                {
                  "required": true,
                  "minVersion": "0.8",
                  "package": "me.roundaround.samplelib.core.mixin",
                  "mixins": ["FooMixin"]
                }
                """;

        String rewritten = LibraryMixinExtractor.rewritePackage(
                mixinConfig,
                "me.roundaround.samplelib",
                "com.example.testmod.samplelib");

        JsonObject parsed = JsonParser.parseString(rewritten).getAsJsonObject();
        assertEquals("com.example.testmod.samplelib.core.mixin",
                parsed.get("package").getAsString(),
                "package field repointed at relocated namespace, sub-package suffix preserved");
        // Other fields untouched.
        assertEquals(true, parsed.get("required").getAsBoolean());
        assertEquals("0.8", parsed.get("minVersion").getAsString());
    }

    @Test
    void rewritePackageRetargetsExactMatchOfLibraryRoot() {
        // Edge case: the library mixin config's package IS the library root,
        // not a sub-package of it. Should still rewrite cleanly.
        String mixinConfig = """
                {"package": "me.roundaround.samplelib"}
                """;

        String rewritten = LibraryMixinExtractor.rewritePackage(
                mixinConfig,
                "me.roundaround.samplelib",
                "com.example.testmod.samplelib");
        JsonObject parsed = JsonParser.parseString(rewritten).getAsJsonObject();
        assertEquals("com.example.testmod.samplelib", parsed.get("package").getAsString());
    }

    @Test
    void rewritePackageLeavesUnrelatedPackageAlone() {
        // A library mixin whose `package` is not under the library root
        // (rare but possible — library author shipped a mixin in a different
        // namespace) gets left untouched.
        String mixinConfig = """
                {"package": "com.thirdparty.something"}
                """;
        String rewritten = LibraryMixinExtractor.rewritePackage(
                mixinConfig,
                "me.roundaround.samplelib",
                "com.example.testmod.samplelib");
        JsonObject parsed = JsonParser.parseString(rewritten).getAsJsonObject();
        assertEquals("com.thirdparty.something", parsed.get("package").getAsString());
    }

    @Test
    void extractEndToEndFabricJar() throws IOException {
        // Build a fixture library JAR carrying fabric.mod.json + two mixin configs.
        File libJar = tempDir.resolve("samplelib-core-1.0.0+26.1.jar").toFile();
        writeJar(libJar, Map.of(
                "fabric.mod.json", """
                        {
                          "schemaVersion": 1,
                          "id": "samplelib",
                          "mixins": [
                            "samplelib.core.mixins.json",
                            "samplelib.client.mixins.json"
                          ]
                        }
                        """,
                "samplelib.core.mixins.json", """
                        {
                          "required": true,
                          "minVersion": "0.8",
                          "package": "me.roundaround.samplelib.core.mixin",
                          "mixins": ["FooMixin"]
                        }
                        """,
                "samplelib.client.mixins.json", """
                        {
                          "required": true,
                          "minVersion": "0.8",
                          "package": "me.roundaround.samplelib.client.mixin",
                          "client": ["BarMixin"]
                        }
                        """
        ));

        Path outputDir = tempDir.resolve("out");
        List<String> newFilenames = LibraryMixinExtractor.extract(
                List.of(libJar),
                "fabric",
                "fabric.mod.json",
                "me.roundaround.samplelib",
                "com.example.testmod.samplelib",
                "testmod",
                outputDir);

        assertEquals(List.of("testmod.samplelib.core.mixins.json",
                        "testmod.samplelib.client.mixins.json"),
                newFilenames,
                "Filenames prefixed with consumer's modId, in iteration order");

        // Verify the extracted content: filename is prefixed but the
        // `package` field is left at the library's original prefix. The
        // dev runtime depends on this — the library JAR's classes are on
        // runtimeClasspath at the un-relocated package, so the renamed
        // config has to point there to resolve at PREPARE phase. Shadow's
        // post-pass rewrites the package field to the relocated prefix
        // when the consumer ships the production JAR.
        Path coreOut = outputDir.resolve("testmod.samplelib.core.mixins.json");
        Path clientOut = outputDir.resolve("testmod.samplelib.client.mixins.json");
        assertTrue(Files.exists(coreOut));
        assertTrue(Files.exists(clientOut));

        JsonObject coreParsed = JsonParser.parseString(Files.readString(coreOut)).getAsJsonObject();
        assertEquals("me.roundaround.samplelib.core.mixin",
                coreParsed.get("package").getAsString(),
                "core mixin package preserved verbatim (Shadow rewrites at JAR-build time)");

        JsonObject clientParsed = JsonParser.parseString(Files.readString(clientOut)).getAsJsonObject();
        assertEquals("me.roundaround.samplelib.client.mixin",
                clientParsed.get("package").getAsString(),
                "client mixin package preserved verbatim (Shadow rewrites at JAR-build time)");
    }

    @Test
    void extractEndToEndNeoforgeJar() throws IOException {
        File libJar = tempDir.resolve("samplelib-core-neoforge.jar").toFile();
        writeJar(libJar, Map.of(
                "META-INF/neoforge.mods.toml", """
                        modLoader = "javafml"
                        loaderVersion = "[1,)"

                        [[mods]]
                        modId = "samplelib"
                        version = "1.0.0"

                        [[mixins]]
                        config = "samplelib.core.mixins.json"
                        """,
                "samplelib.core.mixins.json", """
                        {
                          "required": true,
                          "minVersion": "0.8",
                          "package": "me.roundaround.samplelib.core.mixin"
                        }
                        """
        ));

        Path outputDir = tempDir.resolve("out");
        List<String> newFilenames = LibraryMixinExtractor.extract(
                List.of(libJar),
                "neoforge",
                "META-INF/neoforge.mods.toml",
                "me.roundaround.samplelib",
                "com.example.testmod.samplelib",
                "testmod",
                outputDir);

        assertEquals(List.of("testmod.samplelib.core.mixins.json"), newFilenames);

        // Package preserved verbatim — Shadow rewrites at production
        // bundle time, dev mode reads against the un-relocated library JAR.
        JsonObject parsed = JsonParser.parseString(
                Files.readString(outputDir.resolve("testmod.samplelib.core.mixins.json")))
                .getAsJsonObject();
        assertEquals("me.roundaround.samplelib.core.mixin",
                parsed.get("package").getAsString());
    }

    @Test
    void jarWithoutLoaderManifestAndNoRootMixinsProducesNothing() throws IOException {
        // No fabric.mod.json (the requested manifest) AND no *.mixins.json
        // at the JAR root means there's nothing for either the per-loader
        // path or the TR-017 manifest-free fallback to find.
        File libJar = tempDir.resolve("common-only.jar").toFile();
        writeJar(libJar, Map.of(
                "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n\n",
                // Could even contain a different loader's manifest — irrelevant.
                "META-INF/neoforge.mods.toml", "modLoader = \"javafml\"\n"
        ));

        Path outputDir = tempDir.resolve("out");
        List<String> newFilenames = LibraryMixinExtractor.extract(
                List.of(libJar),
                "fabric",  // looking for fabric.mod.json
                "fabric.mod.json",
                "me.roundaround.samplelib",
                "com.example.testmod.samplelib",
                "testmod",
                outputDir);

        assertTrue(newFilenames.isEmpty(),
                "JAR without the loader's manifest AND no *.mixins.json at root contributes nothing");
    }

    @Test
    void loaderNeutralJarManifestFreeMixinDiscovery() throws IOException {
        // TR-017: a loader-neutral library JAR (no fabric.mod.json /
        // neoforge.mods.toml / mods.toml) ships its mixin configs at the
        // JAR root and the extractor finds them via glob fallback. Sponge
        // Mixin's own JSON format is loader-agnostic, so the rewriting +
        // emit path is the same as the per-loader case.
        File libJar = tempDir.resolve("trove-gui.jar").toFile();
        writeJar(libJar, Map.of(
                "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n\n",
                "trove-gui.mixins.json", """
                        {
                          "required": true,
                          "package": "me.roundaround.trove.client.gui.mixin",
                          "compatibilityLevel": "JAVA_21",
                          "client": [
                            "AbstractWidgetMixin",
                            "GuiGraphicsExtractorAccessor"
                          ],
                          "injectors": {"defaultRequire": 1}
                        }
                        """
        ));

        Path outputDir = tempDir.resolve("out");
        List<String> newFilenames = LibraryMixinExtractor.extract(
                List.of(libJar),
                "fabric",  // would normally look for fabric.mod.json
                "fabric.mod.json",
                "me.roundaround.trove",
                "com.example.examplemod.trove",
                "examplemod",
                outputDir);

        assertEquals(List.of("examplemod.trove-gui.mixins.json"), newFilenames,
                "Manifest-free path picks up the root *.mixins.json with the standard {modId}. prefix");

        JsonObject extracted = JsonParser.parseString(
                Files.readString(outputDir.resolve("examplemod.trove-gui.mixins.json")))
                .getAsJsonObject();
        assertEquals("me.roundaround.trove.client.gui.mixin",
                extracted.get("package").getAsString(),
                "Package field preserved verbatim — dev runtime reads against the un-relocated library JAR; Shadow rewrites at production bundle time");
    }

    @Test
    void loaderNeutralJarWithMultipleRootMixinsAllExtracted() throws IOException {
        // A loader-neutral library with multiple mixin configs at the root
        // gets all of them, in deterministic lexicographic order.
        File libJar = tempDir.resolve("trove-multi.jar").toFile();
        writeJar(libJar, Map.of(
                "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n\n",
                "trove-zebra.mixins.json", """
                        {"package": "me.roundaround.trove.zebra"}
                        """,
                "trove-alpha.mixins.json", """
                        {"package": "me.roundaround.trove.alpha"}
                        """,
                "trove-monkey.mixins.json", """
                        {"package": "me.roundaround.trove.monkey"}
                        """
        ));

        Path outputDir = tempDir.resolve("out");
        List<String> newFilenames = LibraryMixinExtractor.extract(
                List.of(libJar),
                "neoforge",  // irrelevant — no manifest of any kind in the JAR
                "META-INF/neoforge.mods.toml",
                "me.roundaround.trove",
                "com.example.testmod.trove",
                "testmod",
                outputDir);

        assertEquals(List.of(
                        "testmod.trove-alpha.mixins.json",
                        "testmod.trove-monkey.mixins.json",
                        "testmod.trove-zebra.mixins.json"),
                newFilenames,
                "All root .mixins.json files extracted in lexicographic order");
    }

    @Test
    void loaderNeutralJarOnlyScansRootNotSubdirectories() throws IOException {
        // A `.mixins.json` file in a subdirectory is not a valid mixin
        // config registration target for SpongePowered Mixin (the manifest's
        // mixins array carries filenames relative to JAR root). The
        // manifest-free fallback must not pick those up — only files
        // directly at the JAR root count.
        File libJar = tempDir.resolve("trove-stray.jar").toFile();
        writeJar(libJar, Map.of(
                "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n\n",
                "trove-real.mixins.json", """
                        {"package": "me.roundaround.trove.real"}
                        """,
                "some/nested/dir/trove-stray.mixins.json", """
                        {"package": "me.roundaround.trove.stray"}
                        """
        ));

        Path outputDir = tempDir.resolve("out");
        List<String> newFilenames = LibraryMixinExtractor.extract(
                List.of(libJar),
                "fabric",
                "fabric.mod.json",
                "me.roundaround.trove",
                "com.example.testmod.trove",
                "testmod",
                outputDir);

        assertEquals(List.of("testmod.trove-real.mixins.json"), newFilenames,
                "Only root-level *.mixins.json picked up; nested ones ignored");
        assertFalse(Files.exists(outputDir.resolve("testmod.trove-stray.mixins.json")),
                "Stray nested mixin config not extracted");
    }

    @Test
    void manifestPresentTakesPrecedenceOverRootGlob() throws IOException {
        // When BOTH the loader's manifest is present AND there happen to be
        // .mixins.json files at the root that aren't listed in the manifest,
        // the manifest's list wins — manifest-free fallback only kicks in
        // when the manifest is absent. This matches the per-loader semantics
        // (manifest is canonical when it exists).
        File libJar = tempDir.resolve("trove-mixed.jar").toFile();
        writeJar(libJar, Map.of(
                "fabric.mod.json", """
                        {
                          "schemaVersion": 1,
                          "id": "samplelib",
                          "mixins": ["samplelib.declared.mixins.json"]
                        }
                        """,
                "samplelib.declared.mixins.json", """
                        {"package": "me.roundaround.samplelib.declared"}
                        """,
                // An extra mixin config sitting at the root but NOT declared
                // in the manifest — must be ignored by the manifest path.
                "samplelib.undeclared.mixins.json", """
                        {"package": "me.roundaround.samplelib.undeclared"}
                        """
        ));

        Path outputDir = tempDir.resolve("out");
        List<String> newFilenames = LibraryMixinExtractor.extract(
                List.of(libJar),
                "fabric",
                "fabric.mod.json",
                "me.roundaround.samplelib",
                "com.example.testmod.samplelib",
                "testmod",
                outputDir);

        assertEquals(List.of("testmod.samplelib.declared.mixins.json"), newFilenames,
                "Only manifest-declared mixin extracted; root sibling ignored");
        assertFalse(Files.exists(outputDir.resolve("testmod.samplelib.undeclared.mixins.json")));
    }

    @Test
    void manifestReferencingMissingMixinFileIsSkippedSilently() throws IOException {
        File libJar = tempDir.resolve("dangling.jar").toFile();
        writeJar(libJar, Map.of(
                "fabric.mod.json", """
                        {
                          "schemaVersion": 1,
                          "id": "samplelib",
                          "mixins": ["samplelib.core.mixins.json", "samplelib.gone.mixins.json"]
                        }
                        """,
                "samplelib.core.mixins.json", """
                        {"package": "me.roundaround.samplelib.core.mixin"}
                        """
                // samplelib.gone.mixins.json intentionally absent
        ));

        Path outputDir = tempDir.resolve("out");
        List<String> newFilenames = LibraryMixinExtractor.extract(
                List.of(libJar),
                "fabric",
                "fabric.mod.json",
                "me.roundaround.samplelib",
                "com.example.testmod.samplelib",
                "testmod",
                outputDir);

        assertEquals(List.of("testmod.samplelib.core.mixins.json"), newFilenames,
                "Existing config landed; missing one skipped");
        assertFalse(Files.exists(outputDir.resolve("testmod.samplelib.gone.mixins.json")));
    }

    private static void writeJar(File target, Map<String, String> entries) throws IOException {
        try (OutputStream os = Files.newOutputStream(target.toPath());
             JarOutputStream jos = new JarOutputStream(os)) {
            for (var e : entries.entrySet()) {
                jos.putNextEntry(new JarEntry(e.getKey()));
                jos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
        }
    }
}
