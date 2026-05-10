package me.roundaround.allay.dsl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LibraryIdentityTest {

    @Test
    void parseExtractsGroupAndId() {
        LibraryIdentity id = LibraryIdentity.parse("me.roundaround:roundalib");
        assertEquals("me.roundaround", id.group());
        assertEquals("roundalib", id.id());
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
        assertEquals("troveBundle", id.bundleConfigurationName());
        assertEquals("me.roundaround.trove.gen.BundleInfo", id.bundleInfoClass());
        assertEquals("trove", id.assetNamespace());
    }

    @Test
    void moduleArtifactIdSingleAxisOmitsLoader() {
        LibraryIdentity id = LibraryIdentity.parse("me.roundaround:roundalib");
        assertEquals("roundalib-core", id.moduleArtifactId("core", "fabric", false));
        assertEquals("roundalib-gui", id.moduleArtifactId("gui", "neoforge", false));
        // loaderId is unused when perLoader=false, so a null loader id is acceptable.
        assertEquals("roundalib-core", id.moduleArtifactId("core", null, false));
    }

    @Test
    void moduleArtifactIdPerLoaderInsertsLoader() {
        LibraryIdentity id = LibraryIdentity.parse("me.roundaround:trove");
        assertEquals("trove-fabric-core", id.moduleArtifactId("core", "fabric", true));
        assertEquals("trove-neoforge-config-gui", id.moduleArtifactId("config-gui", "neoforge", true));
    }

    @Test
    void moduleArtifactIdRejectsBadInput() {
        LibraryIdentity id = LibraryIdentity.parse("me.roundaround:roundalib");
        assertThrows(IllegalArgumentException.class, () -> id.moduleArtifactId(null, "fabric", false));
        assertThrows(IllegalArgumentException.class, () -> id.moduleArtifactId("", "fabric", false));
        assertThrows(IllegalArgumentException.class, () -> id.moduleArtifactId("core", null, true));
        assertThrows(IllegalArgumentException.class, () -> id.moduleArtifactId("core", "", true));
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
    void bomCoordinateForRoundalib() {
        LibraryIdentity id = LibraryIdentity.parse("me.roundaround:roundalib");
        assertEquals("me.roundaround:roundalib-bom:1.2.3+26.1.4",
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
