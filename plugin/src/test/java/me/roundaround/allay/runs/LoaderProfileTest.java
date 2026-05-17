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
                LoaderProfile.FABRIC.launcherCoordinate("0.16.0", "26.1"));
        assertEquals("fabric.mod.json", LoaderProfile.FABRIC.modManifestPath());
        assertEquals("-Dfabric.development=true", LoaderProfile.FABRIC.developmentJvmArg());
    }

    @Test
    void neoforgeUsesNeoForgedRepoAndTomlManifest() {
        assertEquals("neoforge", LoaderProfile.NEOFORGE.id());
        assertEquals("NeoForged", LoaderProfile.NEOFORGE.repoName());
        assertEquals("https://maven.neoforged.net/releases/", LoaderProfile.NEOFORGE.repoUrl());
        // NeoForge's version string already encodes the MC version,
        // so loader_version goes into the coord verbatim.
        assertEquals("net.neoforged:neoforge:21.0.0",
                LoaderProfile.NEOFORGE.launcherCoordinate("21.0.0", "26.1"));
        assertEquals("META-INF/neoforge.mods.toml", LoaderProfile.NEOFORGE.modManifestPath());
    }

    @Test
    void forgeUsesMinecraftForgeRepoAndTomlManifest() {
        assertEquals("forge", LoaderProfile.FORGE.id());
        assertEquals("MinecraftForge", LoaderProfile.FORGE.repoName());
        assertEquals("https://maven.minecraftforge.net/", LoaderProfile.FORGE.repoUrl());
        // Forge's maven coord uses the {mc}-{forge} convention, so the
        // rendered coord prefixes the configured minecraft_version onto
        // the consumer's loader_version (e.g. 26.1-62.0.9).
        assertEquals("net.minecraftforge:forge:26.1-62.0.9",
                LoaderProfile.FORGE.launcherCoordinate("62.0.9", "26.1"));
        assertEquals("META-INF/mods.toml", LoaderProfile.FORGE.modManifestPath());
    }

    @Test
    void quiltUsesQuiltMcRepoAndJsonManifest() {
        assertEquals("quilt", LoaderProfile.QUILT.id());
        assertEquals("QuiltMC", LoaderProfile.QUILT.repoName());
        assertEquals("https://maven.quiltmc.org/repository/release/", LoaderProfile.QUILT.repoUrl());
        assertEquals("org.quiltmc:quilt-loader:0.27.0",
                LoaderProfile.QUILT.launcherCoordinate("0.27.0", "26.1"));
        assertEquals("quilt.mod.json", LoaderProfile.QUILT.modManifestPath());
    }

    @Test
    void onlyForgePrefixesVersionWithMinecraftVersion() {
        // Behavior flag exposed for callers that render the coord
        // themselves (none today, but the contract is a one-line rule).
        assertTrue(LoaderProfile.FORGE.prefixVersionWithMinecraftVersion());
        assertFalse(LoaderProfile.FABRIC.prefixVersionWithMinecraftVersion());
        assertFalse(LoaderProfile.NEOFORGE.prefixVersionWithMinecraftVersion());
        assertFalse(LoaderProfile.QUILT.prefixVersionWithMinecraftVersion());
    }

    @Test
    void onlyForgeNeedsAUniversalClassifierOnTheLauncherCompileCoord() {
        // Forge's launcher coord (net.minecraftforge:forge:V) has
        // <packaging>pom</packaging> with no <dependencies>; the actual
        // Forge classes (net.minecraftforge.event.*, .client.event.*,
        // .fml.event.lifecycle.*) ship at the :universal classifier.
        // CompilationConfigurator.addLauncherDependency threads this
        // onto the compile coord.
        assertEquals("universal", LoaderProfile.FORGE.launcherClassifier());

        // NeoForge's default classifier IS the universal jar.
        assertNull(LoaderProfile.NEOFORGE.launcherClassifier());

        // Fabric / Quilt: launcher coord is fabric-loader / quilt-loader
        // itself (a real jar at default classifier); no concept of a
        // separate "loader classes" classifier.
        assertNull(LoaderProfile.FABRIC.launcherClassifier());
        assertNull(LoaderProfile.QUILT.launcherClassifier());
    }

    @Test
    void accessTransformsPathFollowsLoaderConvention() {
        // SPEC §5.17: Fabric/Quilt put a per-mod .classtweaker at the JAR
        // root (filename namespaced by modId so multiple mods coexist in
        // dev); NeoForge/Forge use a fixed META-INF/accesstransformer.cfg
        // and discover it via the [[accessTransformers]] TOML array.
        // Class Tweakers are Fabric's v2 successor to access wideners —
        // .classtweaker extension; the legacy `.accesswidener` is gone.
        assertEquals("mymod.classtweaker",
                LoaderProfile.FABRIC.accessTransformsPath("mymod"));
        assertEquals("mymod.classtweaker",
                LoaderProfile.QUILT.accessTransformsPath("mymod"));
        // Different modId — only Fabric / Quilt's path varies.
        assertEquals("other.classtweaker",
                LoaderProfile.FABRIC.accessTransformsPath("other"));

        // NeoForge / Forge's path is constant — the modId arg is ignored.
        assertEquals("META-INF/accesstransformer.cfg",
                LoaderProfile.NEOFORGE.accessTransformsPath("mymod"));
        assertEquals("META-INF/accesstransformer.cfg",
                LoaderProfile.FORGE.accessTransformsPath("mymod"));
        assertEquals("META-INF/accesstransformer.cfg",
                LoaderProfile.NEOFORGE.accessTransformsPath("other"));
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
    void fabricLikeLoadersAndNeoForge26HaveNullLaunchTarget_forgeKeepsItPendingVerification() {
        // Fabric and Quilt: main class IS the launcher (KnotClient); no extra
        // --launchTarget arg needed.
        assertNull(LoaderProfile.FABRIC.clientLaunchTarget());
        assertNull(LoaderProfile.FABRIC.serverLaunchTarget());
        assertNull(LoaderProfile.QUILT.clientLaunchTarget());
        assertNull(LoaderProfile.QUILT.serverLaunchTarget());

        // NeoForge 26.1+ replaced cpw.mods.bootstraplauncher.BootstrapLauncher
        // with net.neoforged.fml.startup.Client / Server, which doesn't accept
        // a --launchTarget arg. The userdev runs.{type} block carries the
        // actual startup contract; the launchTarget fields are null so
        // RunConfigConfigurator's fallback path skips the prefix.
        assertNull(LoaderProfile.NEOFORGE.clientLaunchTarget());
        assertNull(LoaderProfile.NEOFORGE.serverLaunchTarget());
        assertEquals("net.neoforged.fml.startup.Client",
                LoaderProfile.NEOFORGE.clientMainClass());
        assertEquals("net.neoforged.fml.startup.Server",
                LoaderProfile.NEOFORGE.serverMainClass());

        // Forge: 26.1 userdev shape hasn't been verified end-to-end yet, so
        // the legacy BootstrapLauncher + --launchTarget pair stays. When
        // Forge 26.1 is verified, this profile should mirror NeoForge's
        // post-26.1 layout.
        assertEquals("forgeclientuserdev", LoaderProfile.FORGE.clientLaunchTarget());
        assertEquals("forgeserveruserdev", LoaderProfile.FORGE.serverLaunchTarget());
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

    @Test
    void pascalCaseNameCarriesBrandCapitalization() {
        // AL-035: per-loader Constants class defaults to
        // `{LoaderPascalCase}Constants`. NeoForge's mid-string F is the
        // load-bearing case — deriving it from `id()` programmatically
        // would either lose the F or hard-code the special case anyway.
        assertEquals("Fabric", LoaderProfile.FABRIC.pascalCaseName());
        assertEquals("NeoForge", LoaderProfile.NEOFORGE.pascalCaseName());
        assertEquals("Forge", LoaderProfile.FORGE.pascalCaseName());
        assertEquals("Quilt", LoaderProfile.QUILT.pascalCaseName());
    }
}
