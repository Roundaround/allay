package me.roundaround.allay.publish.description;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DescriptionRendererTest {

    private static final Map<String, String> BINDINGS = DescriptionRenderer.buildBindings(
            "com.example",
            "testmod",
            "Test Mod",
            "0.1.0",
            "26.1",
            "0.1.0+26.1");

    @Test
    void plainContentPassesThroughVerbatim() {
        String source = "# My Mod\n\nDoes things.";
        assertEquals(source + "\n", DescriptionRenderer.render(source, DescriptionHost.MODRINTH, Map.of()),
                "Content untouched; the pipeline only normalizes the trailing newline");
    }

    @Test
    void hideMarkersStripBlocksAndTheirCommentsThemselves() {
        String source = """
                # Public
                <!-- modpage:hide -->
                ## Dev notes
                Build with ./gradlew build.
                <!-- /modpage:hide -->
                ## Features
                - foo
                """;
        String result = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, Map.of());
        assertFalse(result.contains("Dev notes"),
                "Hidden block stripped: " + result);
        assertFalse(result.contains("modpage:hide"),
                "Marker comments themselves stripped: " + result);
        assertTrue(result.contains("# Public"));
        assertTrue(result.contains("## Features"));
    }

    @Test
    void keepMarkersUseWhitelistSemantics() {
        // When at least one modpage:keep block exists, ONLY those blocks
        // appear in output — the rest of the file is dropped.
        String source = """
                # GitHub-only intro
                With CI badges, install instructions, etc.

                <!-- modpage:keep -->
                # On the mod page
                Welcome to Test Mod!
                <!-- /modpage:keep -->

                ## More GitHub stuff
                """;
        String result = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, Map.of());
        assertEquals("# On the mod page\nWelcome to Test Mod!", result.strip(),
                "Whitelist mode: only the modpage:keep block content survives");
    }

    @Test
    void multipleKeepBlocksConcatenateInOrder() {
        String source = """
                <!-- modpage:keep -->
                # First
                <!-- /modpage:keep -->

                Junk in the middle.

                <!-- modpage:keep -->
                ## Second
                <!-- /modpage:keep -->
                """;
        String result = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, Map.of());
        assertTrue(result.contains("# First"));
        assertTrue(result.contains("## Second"));
        assertFalse(result.contains("Junk in the middle"),
                "Junk between keep-blocks dropped");
    }

    @Test
    void keepMarkersTakePrecedenceOverHideMarkers() {
        // If both kinds appear, keep-markers win (whitelist semantics
        // override blacklist).
        String source = """
                # Skipped
                <!-- modpage:hide -->this also dropped<!-- /modpage:hide -->

                <!-- modpage:keep -->
                # Kept
                <!-- /modpage:keep -->
                """;
        String result = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, Map.of());
        assertEquals("# Kept", result.strip());
    }

    @Test
    void tokensExpandFromBindings() {
        String source = "# ${MOD_NAME}\nVersion ${VERSION} for Minecraft ${MINECRAFT_VERSION}";
        String result = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, BINDINGS);
        assertEquals("# Test Mod\nVersion 0.1.0 for Minecraft 26.1\n", result);
    }

    @Test
    void allCanonicalTokensExpand() {
        String source = "${GROUP_ID}/${MOD_ID}@${VERSION}+${MINECRAFT_VERSION} ${MOD_NAME} ${FULL_VERSION}";
        String result = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, BINDINGS);
        assertEquals("com.example/testmod@0.1.0+26.1 Test Mod 0.1.0+26.1\n", result);
    }

    @Test
    void unknownTokensLeftInPlace() {
        String source = "# ${MOD_NAME}\n${UNRELATED_KEY} stays";
        String result = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, BINDINGS);
        assertEquals("# Test Mod\n${UNRELATED_KEY} stays\n", result,
                "Unknown tokens preserved verbatim — same behavior as the lang merger");
    }

    @Test
    void emptySourceProducesEmptyOutput() {
        assertEquals("", DescriptionRenderer.render("", DescriptionHost.MODRINTH, BINDINGS));
        assertEquals("", DescriptionRenderer.render(null, DescriptionHost.MODRINTH, BINDINGS));
    }

    @Test
    void renderRunsTrimMarkersBeforeTokenExpansion() {
        // A token inside a hide-block should NOT be expanded — confirming
        // the trim pass runs first.
        String source = """
                <!-- modpage:hide -->
                ${MOD_NAME} dev secret
                <!-- /modpage:hide -->
                # ${MOD_NAME}
                """;
        String result = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, BINDINGS);
        assertFalse(result.contains("dev secret"));
        assertTrue(result.contains("# Test Mod"));
    }

    @Test
    void hostOnlyBlocksSurviveOnlyOnTheirOwnHost() {
        String source = """
                Shared intro.

                <!-- modrinth:only -->
                Also on CurseForge.
                <!-- /modrinth:only -->
                <!-- curseforge:only -->
                Also on Modrinth.
                <!-- /curseforge:only -->

                Shared outro.
                """;
        String modrinth = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, Map.of());
        String curseforge = DescriptionRenderer.render(source, DescriptionHost.CURSEFORGE, Map.of());

        assertTrue(modrinth.contains("Also on CurseForge."));
        assertFalse(modrinth.contains("Also on Modrinth."));
        assertTrue(curseforge.contains("Also on Modrinth."));
        assertFalse(curseforge.contains("Also on CurseForge."));
        // Per-block, not whole-file: an :only block must not discard the rest.
        assertTrue(modrinth.contains("Shared intro."), modrinth);
        assertTrue(modrinth.contains("Shared outro."), modrinth);
        assertTrue(curseforge.contains("Shared intro."), curseforge);
    }

    @Test
    void hostHideBlocksSurviveEverywhereExceptTheirOwnHost() {
        String source = """
                Intro.
                <!-- curseforge:hide -->
                <details><summary>Deep dive</summary>Body.</details>
                <!-- /curseforge:hide -->
                """;
        assertTrue(DescriptionRenderer.render(source, DescriptionHost.MODRINTH, Map.of())
                .contains("Deep dive"));
        assertFalse(DescriptionRenderer.render(source, DescriptionHost.CURSEFORGE, Map.of())
                .contains("Deep dive"));
    }

    @Test
    void hostMarkersLeaveNoCommentsBehind() {
        String source = """
                <!-- modrinth:only -->Kept.<!-- /modrinth:only -->
                <!-- curseforge:only -->Dropped.<!-- /curseforge:only -->
                """;
        String result = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, Map.of());
        assertFalse(result.contains("<!--"), "Marker comments themselves stripped: " + result);
    }

    @Test
    void curseForgeFlavorUnwrapsDetailsIntoHeadings() {
        // CurseForge drops <details> outright, which would silently turn a
        // collapsible into an unlabeled wall of text.
        String source = """
                <details>
                <summary><b>Utilities</b> — the toggles</summary>

                Body text here.

                </details>
                """;
        String modrinth = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, Map.of());
        String curseforge = DescriptionRenderer.render(source, DescriptionHost.CURSEFORGE, Map.of());

        assertTrue(modrinth.contains("<details>"), "Modrinth keeps the collapsible");
        assertFalse(curseforge.contains("<details>"), curseforge);
        assertFalse(curseforge.contains("<summary>"), curseforge);
        assertTrue(curseforge.contains("### Utilities — the toggles"), curseforge);
        assertTrue(curseforge.contains("Body text here."), curseforge);
        assertFalse(curseforge.contains("**Utilities**"),
                "Heading is already emphatic — <b> must not become bold: " + curseforge);
    }

    @Test
    void curseForgeFlavorConvertsSummaryCodeAndEntities() {
        String source = """
                <details>
                <summary><b>Server</b> — <code>&lt;world&gt;/config/mod.toml</code></summary>
                Body.
                </details>
                """;
        String result = DescriptionRenderer.render(source, DescriptionHost.CURSEFORGE, Map.of());
        assertTrue(result.contains("### Server — `<world>/config/mod.toml`"), result);
    }

    @Test
    void curseForgeFlavorDefusesInPageAnchorLinks() {
        // CurseForge has no heading anchors, so the link would be dead.
        String source = "See [Configuration](#configuration) and [Modrinth](https://modrinth.com/mod/x).";
        String result = DescriptionRenderer.render(source, DescriptionHost.CURSEFORGE, Map.of());
        assertTrue(result.contains("See **Configuration**"), result);
        assertTrue(result.contains("[Modrinth](https://modrinth.com/mod/x)"),
                "External links untouched: " + result);
    }

    @Test
    void modrinthFlavorLeavesDetailsAndAnchorsAlone() {
        String source = "<details><summary>S</summary>B</details>\nSee [Configuration](#configuration).";
        String result = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, Map.of());
        assertTrue(result.contains("<details>"));
        assertTrue(result.contains("[Configuration](#configuration)"));
    }

    @Test
    void multipleDetailsBlocksEachUnwrapIndependently() {
        String source = """
                <details><summary>One</summary>First body.</details>
                <details><summary>Two</summary>Second body.</details>
                """;
        String result = DescriptionRenderer.render(source, DescriptionHost.CURSEFORGE, Map.of());
        assertTrue(result.contains("### One"), result);
        assertTrue(result.contains("### Two"), result);
        assertTrue(result.contains("First body."));
        assertTrue(result.contains("Second body."));
    }

    @Test
    void droppedBlocksDoNotLeaveBlankLineRuns() {
        String source = """
                # Title

                <!-- curseforge:only -->
                Dropped.
                <!-- /curseforge:only -->

                ## Next
                """;
        String result = DescriptionRenderer.render(source, DescriptionHost.MODRINTH, Map.of());
        assertFalse(result.contains("\n\n\n"), "Blank-line runs collapsed: " + result.replace("\n", "\\n"));
    }

    @Test
    void hostScopingRunsAfterModpageTrim() {
        // A host block inside a hidden modpage block is gone for both hosts.
        String source = """
                <!-- modpage:hide -->
                <!-- modrinth:only -->dev note<!-- /modrinth:only -->
                <!-- /modpage:hide -->
                # Public
                """;
        assertFalse(DescriptionRenderer.render(source, DescriptionHost.MODRINTH, Map.of())
                .contains("dev note"));
    }
}
