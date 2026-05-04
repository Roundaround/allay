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
        assertEquals(source, DescriptionRenderer.render(source, Map.of()));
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
        String result = DescriptionRenderer.render(source, Map.of());
        assertFalse(result.contains("Dev notes"),
                "Hidden block stripped: " + result);
        assertFalse(result.contains("modpage:hide"),
                "Marker comments themselves stripped: " + result);
        assertTrue(result.contains("# Public"));
        assertTrue(result.contains("## Features"));
    }

    @Test
    void onlyMarkersUseWhitelistSemantics() {
        // When at least one modpage:only block exists, ONLY those blocks
        // appear in output — the rest of the file is dropped.
        String source = """
                # GitHub-only intro
                With CI badges, install instructions, etc.

                <!-- modpage:only -->
                # On the mod page
                Welcome to Test Mod!
                <!-- /modpage:only -->

                ## More GitHub stuff
                """;
        String result = DescriptionRenderer.render(source, Map.of());
        assertEquals("# On the mod page\nWelcome to Test Mod!", result.strip(),
                "Whitelist mode: only the modpage:only block content survives");
    }

    @Test
    void multipleOnlyBlocksConcatenateInOrder() {
        String source = """
                <!-- modpage:only -->
                # First
                <!-- /modpage:only -->

                Junk in the middle.

                <!-- modpage:only -->
                ## Second
                <!-- /modpage:only -->
                """;
        String result = DescriptionRenderer.render(source, Map.of());
        assertTrue(result.contains("# First"));
        assertTrue(result.contains("## Second"));
        assertFalse(result.contains("Junk in the middle"),
                "Junk between only-blocks dropped");
    }

    @Test
    void onlyMarkersTakePrecedenceOverHideMarkers() {
        // If both kinds appear, only-markers win (whitelist semantics
        // override blacklist).
        String source = """
                # Skipped
                <!-- modpage:hide -->this also dropped<!-- /modpage:hide -->

                <!-- modpage:only -->
                # Kept
                <!-- /modpage:only -->
                """;
        String result = DescriptionRenderer.render(source, Map.of());
        assertEquals("# Kept", result.strip());
    }

    @Test
    void tokensExpandFromBindings() {
        String source = "# ${MOD_NAME}\nVersion ${VERSION} for Minecraft ${MINECRAFT_VERSION}";
        String result = DescriptionRenderer.render(source, BINDINGS);
        assertEquals("# Test Mod\nVersion 0.1.0 for Minecraft 26.1", result);
    }

    @Test
    void allCanonicalTokensExpand() {
        String source = "${GROUP_ID}/${MOD_ID}@${VERSION}+${MINECRAFT_VERSION} ${MOD_NAME} ${FULL_VERSION}";
        String result = DescriptionRenderer.render(source, BINDINGS);
        assertEquals("com.example/testmod@0.1.0+26.1 Test Mod 0.1.0+26.1", result);
    }

    @Test
    void unknownTokensLeftInPlace() {
        String source = "# ${MOD_NAME}\n${UNRELATED_KEY} stays";
        String result = DescriptionRenderer.render(source, BINDINGS);
        assertEquals("# Test Mod\n${UNRELATED_KEY} stays", result,
                "Unknown tokens preserved verbatim — same behavior as the lang merger");
    }

    @Test
    void emptySourceProducesEmptyOutput() {
        assertEquals("", DescriptionRenderer.render("", BINDINGS));
        assertEquals("", DescriptionRenderer.render(null, BINDINGS));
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
        String result = DescriptionRenderer.render(source, BINDINGS);
        assertFalse(result.contains("dev secret"));
        assertTrue(result.contains("# Test Mod"));
    }
}
