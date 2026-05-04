package me.roundaround.allay.runs;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void fabricRepoAndManifestAndLauncherAreCanonical() {
        assertEquals("FabricMC", LoaderProfile.FABRIC.repoName());
        assertEquals("https://maven.fabricmc.net/", LoaderProfile.FABRIC.repoUrl());
        assertEquals("net.fabricmc:fabric-loader:0.16.0",
                LoaderProfile.FABRIC.launcherCoordinate("0.16.0"));
        assertEquals("fabric.mod.json", LoaderProfile.FABRIC.modManifestPath());
        assertEquals("-Dfabric.development=true", LoaderProfile.FABRIC.developmentJvmArg());
    }

    @Test
    void neoforgeUsesNeoForgedRepoAndTomlManifest() {
        assertEquals("neoforge", LoaderProfile.NEOFORGE.id());
        assertEquals("NeoForged", LoaderProfile.NEOFORGE.repoName());
        assertEquals("https://maven.neoforged.net/releases/", LoaderProfile.NEOFORGE.repoUrl());
        assertEquals("net.neoforged:neoforge:21.0.0",
                LoaderProfile.NEOFORGE.launcherCoordinate("21.0.0"));
        assertEquals("META-INF/neoforge.mods.toml", LoaderProfile.NEOFORGE.modManifestPath());
    }

    @Test
    void forgeUsesMinecraftForgeRepoAndTomlManifest() {
        assertEquals("forge", LoaderProfile.FORGE.id());
        assertEquals("MinecraftForge", LoaderProfile.FORGE.repoName());
        assertEquals("https://maven.minecraftforge.net/", LoaderProfile.FORGE.repoUrl());
        assertEquals("net.minecraftforge:forge:50.0.0",
                LoaderProfile.FORGE.launcherCoordinate("50.0.0"));
        assertEquals("META-INF/mods.toml", LoaderProfile.FORGE.modManifestPath());
    }

    @Test
    void quiltUsesQuiltMcRepoAndJsonManifest() {
        assertEquals("quilt", LoaderProfile.QUILT.id());
        assertEquals("QuiltMC", LoaderProfile.QUILT.repoName());
        assertEquals("https://maven.quiltmc.org/repository/release/", LoaderProfile.QUILT.repoUrl());
        assertEquals("org.quiltmc:quilt-loader:0.27.0",
                LoaderProfile.QUILT.launcherCoordinate("0.27.0"));
        assertEquals("quilt.mod.json", LoaderProfile.QUILT.modManifestPath());
    }

    @Test
    void fabricCompatibleAddonsTracksLoaderFamily() {
        // Fabric and Quilt accept fabric-api / mod_menu / dev_login conventions.
        assertTrue(LoaderProfile.FABRIC.fabricCompatibleAddons());
        assertTrue(LoaderProfile.QUILT.fabricCompatibleAddons());
        // NeoForge and Forge bundle their own API into the loader artifact and don't
        // share the Fabric-side ecosystem.
        assertFalse(LoaderProfile.NEOFORGE.fabricCompatibleAddons());
        assertFalse(LoaderProfile.FORGE.fabricCompatibleAddons());
    }

    @Test
    void fmlLoadersExposeLaunchTargets_fabricLikeLoadersDoNot() {
        // Fabric and Quilt: main class IS the launcher (KnotClient); no extra
        // --launchTarget arg needed.
        assertNull(LoaderProfile.FABRIC.clientLaunchTarget());
        assertNull(LoaderProfile.FABRIC.serverLaunchTarget());
        assertNull(LoaderProfile.QUILT.clientLaunchTarget());
        assertNull(LoaderProfile.QUILT.serverLaunchTarget());

        // NeoForge / Forge use BootstrapLauncher with --launchTarget <name>
        // to dispatch to the correct entry point (FML's launcher convention).
        assertEquals("neoforgeclientdev", LoaderProfile.NEOFORGE.clientLaunchTarget());
        assertEquals("neoforgeserverdev", LoaderProfile.NEOFORGE.serverLaunchTarget());
        assertEquals("forgeclientuserdev", LoaderProfile.FORGE.clientLaunchTarget());
        assertEquals("forgeserveruserdev", LoaderProfile.FORGE.serverLaunchTarget());

        // BootstrapLauncher is the JVM entry point for both FML loaders.
        assertEquals("cpw.mods.bootstraplauncher.BootstrapLauncher",
                LoaderProfile.NEOFORGE.clientMainClass());
        assertEquals("cpw.mods.bootstraplauncher.BootstrapLauncher",
                LoaderProfile.FORGE.clientMainClass());
    }

    @Test
    void byIdReturnsExactMatch() {
        assertSame(LoaderProfile.FABRIC, LoaderProfile.byId("fabric"));
        assertSame(LoaderProfile.NEOFORGE, LoaderProfile.byId("neoforge"));
        assertSame(LoaderProfile.FORGE, LoaderProfile.byId("forge"));
        assertSame(LoaderProfile.QUILT, LoaderProfile.byId("quilt"));
    }

    @Test
    void byIdRejectsUnknownIdWithListOfValidValues() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> LoaderProfile.byId("FABRIC"));  // case-sensitive
        for (String valid : new String[]{"fabric", "neoforge", "forge", "quilt"}) {
            assertTrue(ex.getMessage().contains(valid),
                    "Error should list valid loader id '" + valid + "': " + ex.getMessage());
        }
    }

    @Test
    void byIdRejectsNull() {
        assertThrows(IllegalArgumentException.class, () -> LoaderProfile.byId(null));
    }
}
