package me.roundaround.allay.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UtilTest {

    @Test
    void toUpperSnakeCaseHandlesAlreadyUpper() {
        assertEquals("ALPHA", Util.toUpperSnakeCase("ALPHA"));
        assertEquals("ALPHA_BETA", Util.toUpperSnakeCase("ALPHA_BETA"));
    }

    @Test
    void toUpperSnakeCaseSplitsCamelCase() {
        assertEquals("FOO_BAR", Util.toUpperSnakeCase("fooBar"));
        assertEquals("FOO_BAR", Util.toUpperSnakeCase("FooBar"));
        assertEquals("MY_VARIANT_NAME", Util.toUpperSnakeCase("myVariantName"));
    }

    @Test
    void toUpperSnakeCaseUppercasesAllLowercase() {
        assertEquals("ALPHA", Util.toUpperSnakeCase("alpha"));
    }

    @Test
    void toUpperSnakeCaseConvertsNonAlphanumericToUnderscore() {
        assertEquals("FOO_BAR", Util.toUpperSnakeCase("foo-bar"));
        assertEquals("FOO_BAR", Util.toUpperSnakeCase("foo_bar"));
        assertEquals("FOO_BAR", Util.toUpperSnakeCase("foo bar"));
        assertEquals("FOO_BAR", Util.toUpperSnakeCase("foo.bar"));
    }

    @Test
    void toUpperSnakeCaseCollapsesMultipleSeparators() {
        assertEquals("FOO_BAR", Util.toUpperSnakeCase("foo--bar"));
        assertEquals("FOO_BAR", Util.toUpperSnakeCase("foo___bar"));
        assertEquals("FOO_BAR", Util.toUpperSnakeCase("foo - bar"));
    }

    @Test
    void toUpperSnakeCaseStripsTrailingUnderscores() {
        assertEquals("FOO", Util.toUpperSnakeCase("foo_"));
        assertEquals("FOO", Util.toUpperSnakeCase("foo___"));
    }

    @Test
    void toUpperSnakeCaseTreatsConsecutiveCapsAsAcronym() {
        // The whole acronym is one chunk; the split happens at the boundary
        // with the next lowercase word.
        assertEquals("XML_PARSER", Util.toUpperSnakeCase("XMLParser"));
        assertEquals("FOO_XML_PARSER", Util.toUpperSnakeCase("fooXMLParser"));
    }

    @Test
    void toUpperSnakeCaseHandlesDigits() {
        assertEquals("ALPHA1", Util.toUpperSnakeCase("alpha1"));
        assertEquals("MC1_21", Util.toUpperSnakeCase("MC1_21"));
    }

    @Test
    void toUpperSnakeCaseHandlesEmpty() {
        assertEquals("", Util.toUpperSnakeCase(""));
    }

    @Test
    void toUpperSnakeCaseRejectsNull() {
        assertThrows(IllegalArgumentException.class, () -> Util.toUpperSnakeCase(null));
    }

    @Test
    void namespaceToPathReplacesDotsWithSlashes() {
        assertEquals("com/example/mymod", Util.namespaceToPath("com.example.mymod"));
        assertEquals("noDots", Util.namespaceToPath("noDots"));
        assertEquals("", Util.namespaceToPath(""));
    }

    @Test
    void namespaceToPathRejectsNull() {
        assertThrows(IllegalArgumentException.class, () -> Util.namespaceToPath(null));
    }

    @Test
    void replacePatchWithWildcardKeepsMajorMinorAndAppendsStar() {
        assertEquals("1.21.*", Util.replacePatchWithWildcard("1.21.2"));
        assertEquals("26.1.*", Util.replacePatchWithWildcard("26.1.0"));
        // Two-segment versions get .* appended (no patch to strip).
        assertEquals("26.1.*", Util.replacePatchWithWildcard("26.1"));
    }

    @Test
    void replacePatchWithWildcardFallsBackToBareWildcardForUnusable() {
        assertEquals("*", Util.replacePatchWithWildcard("1"));
        assertEquals("*", Util.replacePatchWithWildcard(""));
        assertEquals("*", Util.replacePatchWithWildcard(null));
    }
}
