package me.roundaround.allay.util.toml;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TomlDocumentTest {

    @Test
    void parseTopLevelKeyValues() {
        TomlDocument doc = TomlDocument.parse("""
                license = "MIT"
                version = 42
                enabled = true
                """);
        assertEquals("MIT", doc.get("license"));
        assertEquals(42L, doc.get("version"));
        assertEquals(Boolean.TRUE, doc.get("enabled"));
    }

    @Test
    void parseArrayOfTables() {
        TomlDocument doc = TomlDocument.parse("""
                [[mods]]
                modId = "first"

                [[mods]]
                modId = "second"
                """);
        @SuppressWarnings("unchecked")
        List<TomlTable> mods = (List<TomlTable>) doc.get("mods");
        assertEquals(2, mods.size());
        assertEquals("first", mods.get(0).get("modId"));
        assertEquals("second", mods.get(1).get("modId"));
    }

    @Test
    void parseDottedSectionPath() {
        TomlDocument doc = TomlDocument.parse("""
                [[dependencies.testmod]]
                modId = "neoforge"
                versionRange = "[1,)"
                """);
        @SuppressWarnings("unchecked")
        List<TomlTable> deps = (List<TomlTable>) doc.get(List.of("dependencies", "testmod"));
        assertEquals(1, deps.size());
        assertEquals("neoforge", deps.get(0).get("modId"));
    }

    @Test
    void parseDottedKeysWithinTable() {
        TomlDocument doc = TomlDocument.parse("""
                a.b.c = "leaf"
                """);
        assertEquals("leaf", doc.get(List.of("a", "b", "c")));
    }

    @Test
    void containsAndGetOrElseHaveSameSemanticsAsNightConfig() {
        TomlDocument doc = TomlDocument.parse("license = \"MIT\"\n");
        assertTrue(doc.contains("license"));
        assertFalse(doc.contains("missing"));
        assertEquals("MIT", doc.getOrElse("license", "default"));
        assertEquals("default", doc.getOrElse("missing", "default"));
        // List default with empty source returns the default reference, not stored.
        List<String> defaultList = new ArrayList<>();
        List<String> result = doc.getOrElse("missing", defaultList);
        assertTrue(result.isEmpty());
        result.add("mutated");
        assertFalse(doc.contains("missing"), "Default returned, not stored");
    }

    @Test
    void setOnDottedPathCreatesIntermediateTables() {
        TomlDocument doc = TomlDocument.empty();
        List<TomlTable> deps = new ArrayList<>();
        TomlTable dep = TomlDocument.newTable();
        dep.set("modId", "neoforge");
        deps.add(dep);
        doc.set(List.of("dependencies", "testmod"), deps);

        @SuppressWarnings("unchecked")
        List<TomlTable> resolved = (List<TomlTable>) doc.get(List.of("dependencies", "testmod"));
        assertEquals(1, resolved.size());
        assertEquals("neoforge", resolved.get(0).get("modId"));
    }

    @Test
    void renderRoundTripsTopLevelKeys() {
        TomlDocument doc = TomlDocument.parse("""
                license = "MIT"
                modLoader = "javafml"
                """);
        String rendered = doc.render();
        TomlDocument reparsed = TomlDocument.parse(rendered);
        assertEquals("MIT", reparsed.get("license"));
        assertEquals("javafml", reparsed.get("modLoader"));
    }

    @Test
    void renderEmitsArrayOfTablesSyntax() {
        TomlDocument doc = TomlDocument.empty();
        List<TomlTable> mods = new ArrayList<>();
        TomlTable mod = TomlDocument.newTable();
        mod.set("modId", "testmod");
        mods.add(mod);
        doc.set("mods", mods);

        String rendered = doc.render();
        assertTrue(rendered.contains("[[mods]]"),
                "Renders array-of-tables header: " + rendered);
        assertTrue(rendered.contains("modId = \"testmod\""),
                "Renders inner key: " + rendered);
    }

    @Test
    void renderEmitsNestedArrayOfTablesWithDottedName() {
        TomlDocument doc = TomlDocument.empty();
        List<TomlTable> deps = new ArrayList<>();
        TomlTable dep = TomlDocument.newTable();
        dep.set("modId", "neoforge");
        deps.add(dep);
        doc.set(List.of("dependencies", "testmod"), deps);

        String rendered = doc.render();
        assertTrue(rendered.contains("[[dependencies.testmod]]"),
                "Renders dotted nested AOT header: " + rendered);
    }

    @Test
    void renderPreservesInsertionOrderForScalars() {
        TomlDocument doc = TomlDocument.parse("""
                license = "MIT"
                modLoader = "javafml"
                loaderVersion = "[1,)"
                """);
        String rendered = doc.render();
        int licenseIdx = rendered.indexOf("license");
        int loaderIdx = rendered.indexOf("modLoader");
        int versionIdx = rendered.indexOf("loaderVersion");
        assertTrue(licenseIdx < loaderIdx && loaderIdx < versionIdx,
                "Insertion order preserved across render: " + rendered);
    }

    @Test
    void parseMultilineBasicString() {
        TomlDocument doc = TomlDocument.parse("""
                description = \"\"\"
                line one
                line two\"\"\"
                """);
        assertEquals("line one\nline two", doc.get("description"));
    }

    @Test
    void parseLiteralString() {
        TomlDocument doc = TomlDocument.parse("path = 'C:\\Users\\test'\n");
        assertEquals("C:\\Users\\test", doc.get("path"));
    }

    @Test
    void parseStringWithBackslashEscapes() {
        TomlDocument doc = TomlDocument.parse("""
                escaped = "a\\nb\\tc\\"d"
                """);
        assertEquals("a\nb\tc\"d", doc.get("escaped"));
    }

    @Test
    void parseStandardTable() {
        TomlDocument doc = TomlDocument.parse("""
                [section]
                key = "value"
                """);
        Object section = doc.get("section");
        assertTrue(section instanceof TomlTable, "Section parses to TomlTable: " + section);
        assertEquals("value", ((TomlTable) section).get("key"));
    }

    @Test
    void renderMultilineStringForValueWithNewlines() {
        TomlDocument doc = TomlDocument.empty();
        doc.set("description", "first line\nsecond line");
        String rendered = doc.render();
        assertTrue(rendered.contains("\"\"\""),
                "Multi-line string emitted with triple-quote delimiter: " + rendered);
        TomlDocument reparsed = TomlDocument.parse(rendered);
        assertEquals("first line\nsecond line", reparsed.get("description"));
    }

    @Test
    void parseRejectsInlineTableWithActionableMessage() {
        // Inline tables aren't used in mod manifests; reject explicitly so
        // a future addition is bounded to the parser.
        TomlException ex = assertThrows(TomlException.class,
                () -> TomlDocument.parse("config = { a = 1 }\n"));
        assertTrue(ex.getMessage().contains("inline tables"),
                "Cites the unsupported construct: " + ex.getMessage());
    }

    @Test
    void parseRejectsFloatLiteral() {
        TomlException ex = assertThrows(TomlException.class,
                () -> TomlDocument.parse("ratio = 1.5\n"));
        assertTrue(ex.getMessage().contains("non-integer"),
                "Cites the unsupported construct: " + ex.getMessage());
    }

    @Test
    void parseHandlesCommentsAndBlankLines() {
        TomlDocument doc = TomlDocument.parse("""
                # leading comment
                license = "MIT" # trailing comment

                [[mods]]
                # inside-section comment
                modId = "testmod"
                """);
        assertEquals("MIT", doc.get("license"));
        @SuppressWarnings("unchecked")
        List<TomlTable> mods = (List<TomlTable>) doc.get("mods");
        assertEquals("testmod", mods.get(0).get("modId"));
    }

    @Test
    void emptyInputProducesEmptyDocument() {
        TomlDocument doc = TomlDocument.parse("");
        assertNull(doc.get("anything"));
        assertEquals("", doc.render());
    }

    @Test
    void removeOnDottedPath() {
        TomlDocument doc = TomlDocument.parse("""
                [[mods]]
                modId = "testmod"
                interfaceInjections = "META-INF/old.json"
                """);
        @SuppressWarnings("unchecked")
        List<TomlTable> mods = (List<TomlTable>) doc.get("mods");
        TomlTable mod = mods.get(0);
        assertTrue(mod.contains("interfaceInjections"));
        mod.remove("interfaceInjections");
        assertFalse(mod.contains("interfaceInjections"));
    }

    @Test
    void scalarsRenderBeforeSubsections() {
        TomlDocument doc = TomlDocument.empty();
        // Insert in mixed order; the writer should still emit scalars first.
        List<TomlTable> mods = new ArrayList<>();
        TomlTable mod = TomlDocument.newTable();
        mod.set("modId", "testmod");
        mods.add(mod);
        doc.set("mods", mods);
        doc.set("license", "MIT");

        String rendered = doc.render();
        int licenseIdx = rendered.indexOf("license");
        int modsIdx = rendered.indexOf("[[mods]]");
        assertTrue(licenseIdx >= 0 && modsIdx >= 0);
        assertTrue(licenseIdx < modsIdx,
                "Scalar 'license' must appear before [[mods]] header: " + rendered);
    }

    @Test
    void inlineScalarArrayParsedAndRendered() {
        TomlDocument doc = TomlDocument.parse("""
                items = ["a", "b", "c"]
                """);
        @SuppressWarnings("unchecked")
        List<Object> items = (List<Object>) doc.get("items");
        assertNotNull(items);
        assertEquals(3, items.size());
        assertEquals("a", items.get(0));
        String rendered = doc.render();
        assertTrue(rendered.contains("[\"a\", \"b\", \"c\"]"),
                "Inline array round-trips through writer: " + rendered);
    }

    @Test
    void getOnMissingPathReturnsNull() {
        TomlDocument doc = TomlDocument.parse("""
                [[mods]]
                modId = "testmod"
                """);
        // Not an AOT; this is a get on a path that doesn't exist
        assertNull(doc.get(List.of("dependencies", "testmod")));
    }

    @Test
    void appendingToParsedAotPreservesExistingEntries() {
        // Tests the "patcher mutates an existing AOT list" pattern.
        TomlDocument doc = TomlDocument.parse("""
                [[mixins]]
                config = "existing.mixins.json"
                """);
        List<TomlTable> mixins = doc.getOrElse("mixins", new ArrayList<TomlTable>());
        assertEquals(1, mixins.size());
        TomlTable added = TomlDocument.newTable();
        added.set("config", "added.mixins.json");
        mixins.add(added);
        // The list reference IS the storage — re-read sees the mutation.
        @SuppressWarnings("unchecked")
        List<TomlTable> reread = (List<TomlTable>) doc.get("mixins");
        assertEquals(2, reread.size());
        assertEquals("added.mixins.json", reread.get(1).get("config"));
    }
}
