package me.roundaround.allay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class AllayVersionTest {
    @Test
    void readsVersionFromGeneratedResource() {
        String version = AllayVersion.read();
        assertNotEquals("unknown", version, "version.properties should be expanded by processResources");
        assertEquals(System.getProperty("allay.test.expectedVersion"), version,
                "AllayVersion.read() should return the project version stamped at build time");
    }
}
