package me.roundaround.allay.game;

import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackVersionTest {

    // Verbatim shape of the client jar's root version.json, trimmed to the
    // fields Allay reads. Values are the real ones each release ships.
    private static final String MC_26_1 = """
            {
              "id": "26.1",
              "pack_version": { "resource_major": 84, "resource_minor": 0,
                                "data_major": 101, "data_minor": 1 }
            }
            """;

    private static final String MC_26_2 = """
            {
              "id": "26.2",
              "pack_version": { "resource_major": 88, "resource_minor": 0,
                                "data_major": 107, "data_minor": 1 }
            }
            """;

    @Test
    void parsesTheShippedPackVersions() {
        PackVersion v261 = PackVersion.fromVersionJson(MC_26_1, "26.1/client.jar");
        assertEquals(new PackVersion(84, 0, 101, 1), v261);

        PackVersion v262 = PackVersion.fromVersionJson(MC_26_2, "26.2/client.jar");
        assertEquals(new PackVersion(88, 0, 107, 1), v262);
    }

    @Test
    void minorComponentsDefaultToZeroWhenAbsent() {
        // Older descriptors omit the minors; MC itself treats them as 0.
        PackVersion parsed = PackVersion.fromVersionJson(
                "{\"pack_version\":{\"resource_major\":64,\"data_major\":71}}", "old/client.jar");
        assertEquals(new PackVersion(64, 0, 71, 0), parsed);
    }

    @Test
    void missingPackVersionFailsWithAnActionableMessage() {
        // Guessing a pack format would ship a silently-wrong jar, so this
        // has to fail rather than fall back to anything.
        GradleException e = assertThrows(GradleException.class, () ->
                PackVersion.fromVersionJson("{\"id\":\"26.2\"}", "26.2/client.jar"));
        assertTrue(e.getMessage().contains("pack_version"));
        assertTrue(e.getMessage().contains("26.2/client.jar"),
                "message should name the jar so the reader knows which cache entry is bad");
    }

    @Test
    void unparseableDescriptorNamesTheSourceAndTheFix() {
        GradleException e = assertThrows(GradleException.class, () ->
                PackVersion.fromVersionJson("not json at all", "26.2/client.jar"));
        assertTrue(e.getMessage().contains("26.2/client.jar"));
        assertTrue(e.getMessage().contains("cleanGameArtifacts"),
                "a corrupt jar is recoverable — the message should say how");
    }

    @Test
    void roundTripsThroughTheSidecar() {
        PackVersion original = new PackVersion(88, 0, 107, 1);
        assertEquals(original, PackVersion.fromJson(original.toJson()));
    }
}
