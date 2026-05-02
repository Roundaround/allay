package me.roundaround.allay.runs;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class LoaderProfileTest {

    @Test
    void fabricUsesKnotLauncherEntryPoints() {
        assertEquals("fabric", LoaderProfile.FABRIC.id());
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotClient",
                LoaderProfile.FABRIC.clientMainClass());
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotServer",
                LoaderProfile.FABRIC.serverMainClass());
    }

    @Test
    void clientAndServerMainClassesDiffer() {
        assertNotEquals(LoaderProfile.FABRIC.clientMainClass(), LoaderProfile.FABRIC.serverMainClass());
    }
}
