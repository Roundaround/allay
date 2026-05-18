package me.roundaround.allay.dsl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LibraryIdentityTest {

    @Test
    void parseExtractsGroupAndId() {
        LibraryIdentity id = LibraryIdentity.parse("me.roundaround:samplelib");
        assertEquals("me.roundaround", id.group());
        assertEquals("samplelib", id.id());
    }

    @Test
    void rejectsBlankAndNullAndMissingColon() {
        assertThrows(IllegalArgumentException.class, () -> LibraryIdentity.parse(null));
        assertThrows(IllegalArgumentException.class, () -> LibraryIdentity.parse(""));
        assertThrows(IllegalArgumentException.class, () -> LibraryIdentity.parse("   "));
        assertThrows(IllegalArgumentException.class, () -> LibraryIdentity.parse("noColon"));
    }

    @Test
    void rejectsLeadingTrailingOrExtraColons() {
        assertThrows(IllegalArgumentException.class, () -> LibraryIdentity.parse(":missing-group"));
        assertThrows(IllegalArgumentException.class, () -> LibraryIdentity.parse("missing-id:"));
        // Coordinate prefix only — full Maven coords (group:id:version) are not accepted.
        assertThrows(IllegalArgumentException.class, () -> LibraryIdentity.parse("me.roundaround:trove:5.0.0"));
    }

    @Test
    void derivedAccessorsMatchSpec() {
        LibraryIdentity id = LibraryIdentity.parse("me.roundaround:trove");
        assertEquals("me.roundaround.trove", id.packagePrefix());
        assertEquals("me.roundaround.trove.gen.BundleInfo", id.bundleInfoClass());
        assertEquals("trove", id.assetNamespace());
    }

    @Test
    void bundleConfigurationNameIsLiteralAcrossEveryLibraryId() {
        // AL-002: the literal `libBundle` configuration replaces the
        // per-libId `{libId}Bundle` derivation. Pin both the constant
        // values themselves and the fact that they're independent of
        // the parsed library id — different ids resolve to the SAME
        // configuration name (one library bundling slot per project).
        assertEquals("libBundle", LibraryIdentity.BUNDLE_CONFIGURATION_NAME);
        assertEquals("libBundleSources", LibraryIdentity.BUNDLE_SOURCES_CONFIGURATION_NAME);
    }

    @Test
    void bomCoordinateFollowsLibIdBomNamingAndProjectVersionLayout() {
        LibraryIdentity id = LibraryIdentity.parse("me.roundaround:trove");
        // {libGroup}:{libId}-bom:{version}+{minecraftVersion}, mirroring
        // the {libGroup}:{libId}-{module}:{version}+{minecraftVersion}
        // shape of every other Trove publication (Trove SPEC §3.3).
        assertEquals("me.roundaround:trove-bom:5.0.0+26.1",
                id.bomCoordinate("5.0.0", "26.1"));
    }

    @Test
    void bomCoordinateForSamplelib() {
        LibraryIdentity id = LibraryIdentity.parse("me.roundaround:samplelib");
        assertEquals("me.roundaround:samplelib-bom:1.2.3+26.1.4",
                id.bomCoordinate("1.2.3", "26.1.4"));
    }

    @Test
    void bomCoordinateRejectsBlankVersionOrMcVersion() {
        LibraryIdentity id = LibraryIdentity.parse("me.roundaround:trove");
        assertThrows(IllegalArgumentException.class, () -> id.bomCoordinate(null, "26.1"));
        assertThrows(IllegalArgumentException.class, () -> id.bomCoordinate("", "26.1"));
        assertThrows(IllegalArgumentException.class, () -> id.bomCoordinate("   ", "26.1"));
        assertThrows(IllegalArgumentException.class, () -> id.bomCoordinate("5.0.0", null));
        assertThrows(IllegalArgumentException.class, () -> id.bomCoordinate("5.0.0", ""));
    }
}
