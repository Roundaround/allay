package me.roundaround.allay.versions;

import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


/**
 * Standalone unit tests for the AL-010 curated version table. Each
 * resolver is exercised on a known-present row, a known-missing row,
 * an unknown MC version, and an unknown loader name to pin the
 * actionable-error contract — when the table can't satisfy a
 * {@code =latest} request, the consumer must get a message that names
 * the offending property + the next step (set explicitly / use a known
 * version).
 */
class VersionDefaultsTest {

    @Test
    void isSentinelMatchesCaseInsensitivelyWithTrimming() {
        assertTrue(VersionDefaults.isSentinel("latest"));
        assertTrue(VersionDefaults.isSentinel("Latest"));
        assertTrue(VersionDefaults.isSentinel("LATEST"));
        assertTrue(VersionDefaults.isSentinel("  latest  "));

        assertFalse(VersionDefaults.isSentinel(null),
                "null is not a sentinel — caller should treat as 'property absent'");
        assertFalse(VersionDefaults.isSentinel(""));
        assertFalse(VersionDefaults.isSentinel("0.18.5"));
        assertFalse(VersionDefaults.isSentinel("latest-snapshot"),
                "partial matches must not trigger sentinel resolution");
    }

    @Test
    void knownMinecraftVersionsExposes26_1() {
        assertTrue(VersionDefaults.knownMinecraftVersions().contains("26.1"),
                "26.1 is Allay's first first-class target — must always be in the table");
    }

    @Test
    void getReturnsPairingForKnownMinecraftVersion() {
        VersionDefaults.VersionPairing pairing = VersionDefaults.get("26.1");
        assertNotNull(pairing);
        assertEquals("0.18.5", pairing.loaders().fabric());
        assertEquals("26.1.2.41-beta", pairing.loaders().neoforge());
        assertEquals("62.0.9", pairing.loaders().forge());
        assertEquals("0.148.0+26.1.2", pairing.fabricApi());
        assertEquals("18.0.0-alpha.8", pairing.modMenu());
    }

    @Test
    void getReturnsNullForUnknownMinecraftVersion() {
        assertNull(VersionDefaults.get("99.99"),
                "unknown MC version returns null — the actionable error comes from the resolvers, not this accessor");
    }

    @Test
    void resolveLoaderVersionReturnsTableValuesForKnownLoaders() {
        assertEquals("0.18.5", VersionDefaults.resolveLoaderVersion("26.1", "fabric"));
        assertEquals("26.1.2.41-beta", VersionDefaults.resolveLoaderVersion("26.1", "neoforge"));
        assertEquals("62.0.9", VersionDefaults.resolveLoaderVersion("26.1", "forge"));
    }

    @Test
    void resolveLoaderVersionThrowsForUnknownMinecraftVersion() {
        GradleException ex = assertThrows(GradleException.class,
                () -> VersionDefaults.resolveLoaderVersion("99.99", "fabric"));
        assertTrue(ex.getMessage().contains("loader_version=latest"),
                "error should name the property: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("99.99"),
                "error should echo the offending MC version: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("26.1"),
                "error should hint at known versions: " + ex.getMessage());
    }

    @Test
    void resolveLoaderVersionThrowsForUnknownLoaderName() {
        GradleException ex = assertThrows(GradleException.class,
                () -> VersionDefaults.resolveLoaderVersion("26.1", "bogus"));
        assertTrue(ex.getMessage().contains("loader=\"bogus\""),
                "error should quote the unknown loader name: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("fabric, neoforge, forge"),
                "error should list the supported loaders: " + ex.getMessage());
    }

    @Test
    void resolveFabricApiReturnsTableValue() {
        assertEquals("0.148.0+26.1.2", VersionDefaults.resolveFabricApi("26.1"));
    }

    @Test
    void resolveFabricApiThrowsForUnknownMinecraftVersion() {
        GradleException ex = assertThrows(GradleException.class,
                () -> VersionDefaults.resolveFabricApi("99.99"));
        assertTrue(ex.getMessage().contains("fabric_version=latest"));
    }

    @Test
    void resolveModMenuReturnsTableValue() {
        assertEquals("18.0.0-alpha.8", VersionDefaults.resolveModMenu("26.1"));
    }

    @Test
    void resolveModMenuThrowsForUnknownMinecraftVersion() {
        GradleException ex = assertThrows(GradleException.class,
                () -> VersionDefaults.resolveModMenu("99.99"));
        assertTrue(ex.getMessage().contains("mod_menu_version=latest"));
    }
}
