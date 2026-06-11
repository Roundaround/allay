package me.roundaround.allay.publish;

import me.roundaround.allay.game.MojangManifest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GameVersionResolverTest {

    /** Newest-first, mirroring the real Mojang manifest: releases interleaved with snapshots. */
    private static MojangManifest manifest() {
        return new MojangManifest(
                new MojangManifest.Latest("26.1.2", "26.2-pre-6"),
                List.of(
                        entry("26.2-pre-6", "snapshot"),
                        entry("26.1.2", "release"),
                        entry("26.1.2-rc-1", "snapshot"),
                        entry("26.1.1", "release"),
                        entry("26.1.1-rc-1", "snapshot"),
                        entry("26.1", "release"),
                        entry("26.1-rc-3", "snapshot"),
                        entry("26.0", "release")));
    }

    private static MojangManifest.VersionEntry entry(String id, String type) {
        return new MojangManifest.VersionEntry(id, type, "", "");
    }

    @Test
    void expandsRangeToInclusiveReleasesOldestToNewest() {
        GameVersionResolver.Resolved r = GameVersionResolver.resolve(
                List.of(), "26.1", "26.1.2", "26.1", manifest());
        assertEquals(List.of("26.1", "26.1.1", "26.1.2"), r.gameVersions(),
                "snapshots between point releases are dropped");
        assertEquals("26.1-26.1.2", r.displayRange());
    }

    @Test
    void rangeEndpointsCanBeGivenNewestFirst() {
        GameVersionResolver.Resolved r = GameVersionResolver.resolve(
                List.of(), "26.1.2", "26.1", "26.1", manifest());
        assertEquals(List.of("26.1", "26.1.1", "26.1.2"), r.gameVersions());
        assertEquals("26.1-26.1.2", r.displayRange());
    }

    @Test
    void singleVersionRangeRendersWithoutDash() {
        GameVersionResolver.Resolved r = GameVersionResolver.resolve(
                List.of(), "26.1", "26.1", "26.1", manifest());
        assertEquals(List.of("26.1"), r.gameVersions());
        assertEquals("26.1", r.displayRange());
    }

    @Test
    void explicitListWinsAndIsOrderedOldestToNewest() {
        GameVersionResolver.Resolved r = GameVersionResolver.resolve(
                List.of("26.1.2", "26.1"), "26.0", "26.0", "26.1", manifest());
        assertEquals(List.of("26.1", "26.1.2"), r.gameVersions(),
                "explicit list takes precedence over the range and is manifest-ordered");
        assertEquals("26.1-26.1.2", r.displayRange());
    }

    @Test
    void noListNoRangeFallsBackToSingle() {
        GameVersionResolver.Resolved r = GameVersionResolver.resolve(
                List.of(), null, null, "26.1", manifest());
        assertEquals(List.of("26.1"), r.gameVersions());
        assertEquals("26.1", r.displayRange());
    }

    @Test
    void rangeWithoutManifestKeepsEndpoints() {
        GameVersionResolver.Resolved r = GameVersionResolver.resolve(
                List.of(), "26.1", "26.1.2", "26.1", null);
        assertEquals(List.of("26.1", "26.1.2"), r.gameVersions(),
                "no manifest → can't enumerate, endpoints only");
        assertEquals("26.1-26.1.2", r.displayRange());
    }

    @Test
    void unknownRangeEndpointThrowsActionably() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () ->
                GameVersionResolver.resolve(List.of(), "26.1", "99.9", "26.1", manifest()));
        assertEquals(true, ex.getMessage().contains("99.9"));
    }
}
