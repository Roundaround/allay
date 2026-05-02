package me.roundaround.allay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConstantsTest {

    @Test
    void snapshotOfStripsPatchAndAppendsSnapshot() {
        assertEquals("2.0-SNAPSHOT", Constants.snapshotOf("2.0.0"));
        assertEquals("1.5-SNAPSHOT", Constants.snapshotOf("1.5.3"));
    }

    @Test
    void snapshotOfLeavesAlreadySnapshotVersionsAlone() {
        assertEquals("0.1.0-SNAPSHOT", Constants.snapshotOf("0.1.0-SNAPSHOT"));
        assertEquals("1.0.0-rc1", Constants.snapshotOf("1.0.0-rc1"));
    }

    @Test
    void fabricApiCoordinatesAppendsMinecraftVersionWhenAbsent() {
        assertEquals("net.fabricmc.fabric-api:fabric-api:0.100.0+26.1",
                Constants.fabricApiCoordinates("0.100.0", "26.1"));
    }

    @Test
    void fabricApiCoordinatesPassesThroughWhenVersionContainsPlus() {
        // Consumer pinned a specific game-version build — leave it alone.
        assertEquals("net.fabricmc.fabric-api:fabric-api:0.100.0+26.0",
                Constants.fabricApiCoordinates("0.100.0+26.0", "26.1"));
    }

    @Test
    void pluginApiCoordinatesUsesApiClassifier() {
        assertEquals("me.roundaround:allay:0.1.0-SNAPSHOT:api",
                Constants.pluginApiCoordinates("0.1.0-SNAPSHOT"));
    }
}
