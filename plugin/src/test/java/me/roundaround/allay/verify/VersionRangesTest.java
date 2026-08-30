package me.roundaround.allay.verify;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionRangesTest {

    @Test
    void minorLineCollapsesPatchComponents() {
        assertEquals("26.1", VersionRanges.minorLine("26.1"));
        assertEquals("26.1", VersionRanges.minorLine("26.1.2"));
        assertEquals("26.2", VersionRanges.minorLine("26.2"));
    }

    @Test
    void minorLineIsNullForSnapshotIds() {
        assertNull(VersionRanges.minorLine("26w14a"));
        assertNull(VersionRanges.minorLine("26"));
    }

    @Test
    void nextMinorLineIncrementsTheMinor() {
        assertEquals("26.2", VersionRanges.nextMinorLine("26.1"));
        assertEquals("26.2", VersionRanges.nextMinorLine("26.1.2"));
        assertEquals("26.3", VersionRanges.nextMinorLine("26.2"));
        assertEquals("27.1", VersionRanges.nextMinorLine("27.0.14"));
        assertNull(VersionRanges.nextMinorLine("26w14a"));
    }

    @Test
    void compareOrdersNumericSegmentsNumerically() {
        assertTrue(VersionRanges.compare("26.10", "26.9") > 0);
        assertTrue(VersionRanges.compare("26.1", "26.1.2") < 0);
        assertEquals(0, VersionRanges.compare("26.1", "26.1"));
        assertEquals(0, VersionRanges.compare("26.1.0", "26.1"));
    }

    // ---- Fabric predicates ----

    @Test
    void fabricWildcardAdmitsItsOwnLineOnly() {
        assertTrue(VersionRanges.fabricAdmits("26.1.*", "26.1"));
        assertTrue(VersionRanges.fabricAdmits("26.1.*", "26.1.2"));
        assertFalse(VersionRanges.fabricAdmits("26.1.*", "26.2"));
        assertFalse(VersionRanges.fabricAdmits("26.1.*", "26.10"));
    }

    @Test
    void fabricStarAdmitsEverything() {
        assertTrue(VersionRanges.fabricAdmits("*", "26.2"));
        assertTrue(VersionRanges.fabricAdmits("", "26.2"));
        assertTrue(VersionRanges.fabricAdmits(null, "26.2"));
    }

    @Test
    void fabricConjunctionRequiresEveryAtom() {
        assertTrue(VersionRanges.fabricAdmits(">=26.1 <26.2", "26.1.2"));
        assertFalse(VersionRanges.fabricAdmits(">=26.1 <26.2", "26.2"));
        assertFalse(VersionRanges.fabricAdmits(">=26.1 <26.2", "26.0"));
    }

    @Test
    void fabricDisjunctionAcceptsEitherTerm() {
        assertTrue(VersionRanges.fabricAdmits("26.1.*,26.2.*", "26.2"));
        assertTrue(VersionRanges.fabricAdmits("26.1.*,26.2.*", "26.1.2"));
        assertFalse(VersionRanges.fabricAdmits("26.1.*,26.2.*", "26.3"));
    }

    @Test
    void fabricTildeAndCaretBoundTheirLines() {
        assertTrue(VersionRanges.fabricAdmits("~26.1.2", "26.1.4"));
        assertFalse(VersionRanges.fabricAdmits("~26.1.2", "26.2"));
        assertTrue(VersionRanges.fabricAdmits("^26.1.2", "26.9"));
        assertFalse(VersionRanges.fabricAdmits("^26.1.2", "27.0"));
    }

    @Test
    void unrecognizedFabricSyntaxIsReportedNotGuessed() {
        assertThrows(VersionRanges.UnsupportedSyntaxException.class,
                () -> VersionRanges.fabricAdmits("nightly-ish", "26.1"));
    }

    // ---- Maven ranges ----

    @Test
    void mavenBoundedRangeExcludesTheNextLine() {
        assertTrue(VersionRanges.mavenRangeAdmits("[26.1,26.2)", "26.1"));
        assertTrue(VersionRanges.mavenRangeAdmits("[26.1,26.2)", "26.1.2"));
        assertFalse(VersionRanges.mavenRangeAdmits("[26.1,26.2)", "26.2"));
    }

    @Test
    void mavenOpenRangeAdmitsEveryFutureVersion() {
        assertTrue(VersionRanges.mavenRangeAdmits("[26.1,)", "26.1"));
        assertTrue(VersionRanges.mavenRangeAdmits("[26.1,)", "26.2"));
        assertTrue(VersionRanges.mavenRangeAdmits("[26.1,)", "99.0"));
    }

    @Test
    void bareVersionIsMavensSoftRecommendationSoItAdmitsEverything() {
        // Not an equality constraint: FML resolves this through Maven's
        // VersionRange, where an unbracketed value is a recommendation.
        assertTrue(VersionRanges.mavenRangeAdmits("26.1", "26.2"));
    }

    @Test
    void mavenBracketInclusivityIsHonored() {
        assertTrue(VersionRanges.mavenRangeAdmits("[26.1,26.2]", "26.2"));
        assertFalse(VersionRanges.mavenRangeAdmits("(26.1,26.2)", "26.1"));
        assertTrue(VersionRanges.mavenRangeAdmits("[26.1]", "26.1"));
        assertFalse(VersionRanges.mavenRangeAdmits("[26.1]", "26.1.2"));
    }

    @Test
    void mavenMultiIntervalRangeIsADisjunction() {
        assertTrue(VersionRanges.mavenRangeAdmits("[26.1,26.2),[26.4,26.5)", "26.4.1"));
        assertFalse(VersionRanges.mavenRangeAdmits("[26.1,26.2),[26.4,26.5)", "26.3"));
    }

    @Test
    void malformedMavenRangeIsReportedNotGuessed() {
        assertThrows(VersionRanges.UnsupportedSyntaxException.class,
                () -> VersionRanges.mavenRangeAdmits("[26.1,26.2", "26.1"));
        assertThrows(VersionRanges.UnsupportedSyntaxException.class,
                () -> VersionRanges.mavenRangeAdmits("[26.1,26.2) or so", "26.1"));
    }
}
