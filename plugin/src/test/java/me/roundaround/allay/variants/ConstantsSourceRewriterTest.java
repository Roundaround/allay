package me.roundaround.allay.variants;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConstantsSourceRewriterTest {

    @Test
    void replacesBaseInActiveVariantInitializer() {
        String source = """
                package com.example.testmod.generated;

                public final class Constants {
                    public static final Variant ACTIVE_VARIANT = Variant.BASE;
                    private Constants() {}
                }
                """;
        String result = ConstantsSourceRewriter.rewrite(source, "ALPHA");
        assertTrue(result.contains("ACTIVE_VARIANT = Variant.ALPHA;"),
                "Right-hand side of ACTIVE_VARIANT initializer rewritten: " + result);
        assertTrue(!result.contains("Variant.BASE"),
                "Original Variant.BASE no longer appears: " + result);
    }

    @Test
    void preservesSurroundingWhitespace() {
        // Awkward but valid spacing — confirms the regex captures around the equals.
        String source = "Variant ACTIVE_VARIANT   =   Variant.BASE  ;";
        String result = ConstantsSourceRewriter.rewrite(source, "BETA");
        assertEquals("Variant ACTIVE_VARIANT   =   Variant.BETA  ;", result);
    }

    @Test
    void noMatchingPatternLeavesSourceUntouched() {
        // No ACTIVE_VARIANT initializer of the expected shape — nothing to rewrite.
        String source = "public static final String VERSION = \"1.0.0\";";
        assertEquals(source, ConstantsSourceRewriter.rewrite(source, "ALPHA"));
    }

    @Test
    void rewritesEveryOccurrenceWhenMultiplePresent() {
        // Edge case: more than one initializer line. Each gets its right-hand side
        // updated to the same target; mostly for safety in case a future variant
        // uses two parallel constants.
        String source = """
                public static final Variant ACTIVE_VARIANT = Variant.BASE;
                public static final Variant SECONDARY = Variant.BASE;
                public static final Variant ACTIVE_VARIANT = Variant.OTHER;
                """;
        String result = ConstantsSourceRewriter.rewrite(source, "ALPHA");
        // Both ACTIVE_VARIANT initializers updated; SECONDARY untouched (different LHS).
        long alphaCount = result.lines()
                .filter(line -> line.contains("ACTIVE_VARIANT = Variant.ALPHA"))
                .count();
        assertEquals(2, alphaCount, "Both ACTIVE_VARIANT lines rewritten: " + result);
        assertTrue(result.contains("SECONDARY = Variant.BASE"),
                "Non-ACTIVE_VARIANT initializer left alone: " + result);
    }

    @Test
    void nullSourceReturnsNull() {
        assertNull(ConstantsSourceRewriter.rewrite(null, "ALPHA"));
    }
}
