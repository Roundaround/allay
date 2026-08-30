package me.roundaround.allay.verify;

import me.roundaround.allay.game.PackVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DerivedVersionVerifierTest {

    /** MC 26.2's own numbers, as read out of its client jar's version.json. */
    private static final PackVersion MC_26_2 = new PackVersion(88, 0, 107, 0);
    private static final PackVersion MC_26_1 = new PackVersion(84, 0, 101, 0);

    private static final Set<String> LOADER_CHAIN = Set.of(
            "populateModResources", "patchGameJarForInjection", "runClient", "runServer");

    @TempDir
    Path emitted;

    @Test
    void passesWhenEveryDerivedValueMatchesTheTargetedVersion() throws IOException {
        writePackMcmeta(88, 0);
        writeFabricManifest("26.2.*");

        Map<String, DerivedVersionCheck> checks = run("26.2", "fabric", MC_26_2);

        assertEquals(DerivedVersionCheck.Status.PASS,
                checks.get(DerivedVersionVerifier.PACK_FORMAT).status());
        assertEquals(DerivedVersionCheck.Status.PASS,
                checks.get(DerivedVersionVerifier.PACK_COMPAT_RANGE).status());
        assertEquals(DerivedVersionCheck.Status.PASS,
                checks.get(DerivedVersionVerifier.MINECRAFT_DEPENDENCY).status());
        assertEquals(DerivedVersionCheck.Status.PASS,
                checks.get(DerivedVersionVerifier.LOADER_CHAIN).status());
    }

    /**
     * The leak this task exists to have caught: main targeted 26.2 while
     * the pack format stayed pinned to 26.1's 84.
     */
    @Test
    void catchesAPackFormatPinnedToAnotherMinecraftVersion() throws IOException {
        writePackMcmeta(84, 0);
        writeFabricManifest("26.2.*");

        DerivedVersionCheck check = run("26.2", "fabric", MC_26_2)
                .get(DerivedVersionVerifier.PACK_FORMAT);

        assertEquals(DerivedVersionCheck.Status.FAIL, check.status());
        assertEquals("84", check.emitted());
        assertEquals("88", check.expected());
    }

    @Test
    void catchesACompatRangePinnedToAnotherMinecraftVersion() throws IOException {
        writePackMcmeta(88, 84, 0);
        writeFabricManifest("26.2.*");

        DerivedVersionCheck check = run("26.2", "fabric", MC_26_2)
                .get(DerivedVersionVerifier.PACK_COMPAT_RANGE);

        assertEquals(DerivedVersionCheck.Status.FAIL, check.status());
        assertTrue(check.detail().contains("min_format declares [84, 0]"), check.detail());
    }

    @Test
    void catchesAMissingCompatRangeAboveMinecraftsThreshold() throws IOException {
        Files.writeString(emitted.resolve("pack.mcmeta"),
                "{\"pack\": {\"description\": \"d\", \"pack_format\": 88}}");
        writeFabricManifest("26.2.*");

        DerivedVersionCheck check = run("26.2", "fabric", MC_26_2)
                .get(DerivedVersionVerifier.PACK_COMPAT_RANGE);

        assertEquals(DerivedVersionCheck.Status.FAIL, check.status());
        assertTrue(check.detail().contains("min_format is absent"), check.detail());
        assertTrue(check.detail().contains("max_format is absent"), check.detail());
    }

    /** Leak 2: derived from minecraft_version, but into an open interval. */
    @Test
    void catchesAnUnboundedNeoforgeVersionRange() throws IOException {
        writePackMcmeta(84, 0);
        writeTomlManifest("[26.1,)");

        DerivedVersionCheck check = run("26.1", "neoforge", MC_26_1)
                .get(DerivedVersionVerifier.MINECRAFT_DEPENDENCY);

        assertEquals(DerivedVersionCheck.Status.FAIL, check.status());
        assertEquals("[26.1,)", check.emitted());
        assertTrue(check.detail().contains("also admits Minecraft 26.2"), check.detail());
    }

    @Test
    void acceptsABoundedNeoforgeVersionRange() throws IOException {
        writePackMcmeta(84, 0);
        writeTomlManifest("[26.1,26.2)");

        assertEquals(DerivedVersionCheck.Status.PASS,
                run("26.1", "neoforge", MC_26_1)
                        .get(DerivedVersionVerifier.MINECRAFT_DEPENDENCY).status());
    }

    @Test
    void catchesARangeThatExcludesTheVersionItWasBuiltAgainst() throws IOException {
        writePackMcmeta(88, 0);
        writeFabricManifest("26.1.*");

        DerivedVersionCheck check = run("26.2", "fabric", MC_26_2)
                .get(DerivedVersionVerifier.MINECRAFT_DEPENDENCY);

        assertEquals(DerivedVersionCheck.Status.FAIL, check.status());
        assertTrue(check.detail().contains("built against"), check.detail());
    }

    @Test
    void catchesADegradedProjectThatConfiguredNoLoaderChain() throws IOException {
        writePackMcmeta(88, 0);
        writeFabricManifest("26.2.*");

        List<DerivedVersionCheck> checks = DerivedVersionVerifier.verify(
                new DerivedVersionVerifier.Inputs(
                        emitted, MC_26_2, "26.2", "fabric", "testmod", "fabric.mod.json",
                        Set.of("compileJava", "allayResolveVersions"), LOADER_CHAIN));

        DerivedVersionCheck check = byName(checks).get(DerivedVersionVerifier.LOADER_CHAIN);
        assertEquals(DerivedVersionCheck.Status.FAIL, check.status());
        assertTrue(check.detail().contains("populateModResources"), check.detail());
    }

    @Test
    void skipsThePackChecksWhenTheConsumerAuthoredTheirOwnPackMcmeta() throws IOException {
        writeFabricManifest("26.2.*");

        Map<String, DerivedVersionCheck> checks = run("26.2", "fabric", MC_26_2);

        assertEquals(DerivedVersionCheck.Status.SKIP,
                checks.get(DerivedVersionVerifier.PACK_FORMAT).status());
        assertEquals(DerivedVersionCheck.Status.SKIP,
                checks.get(DerivedVersionVerifier.PACK_COMPAT_RANGE).status());
    }

    @Test
    void skipsTheDependencyCheckOnAVersionWithNoNumericMinorToBoundAgainst() throws IOException {
        writePackMcmeta(88, 0);
        writeTomlManifest("[26w14a,)");

        DerivedVersionCheck check = run("26w14a", "neoforge", MC_26_2)
                .get(DerivedVersionVerifier.MINECRAFT_DEPENDENCY);

        assertEquals(DerivedVersionCheck.Status.SKIP, check.status());
        assertTrue(check.detail().contains("no next"), check.detail());
    }

    private Map<String, DerivedVersionCheck> run(String mc, String loaderId, PackVersion packVersion)
            throws IOException {
        String manifestPath = "fabric".equals(loaderId)
                ? "fabric.mod.json"
                : "META-INF/neoforge.mods.toml";
        return byName(DerivedVersionVerifier.verify(new DerivedVersionVerifier.Inputs(
                emitted, packVersion, mc, loaderId, "testmod", manifestPath,
                LOADER_CHAIN, LOADER_CHAIN)));
    }

    private static Map<String, DerivedVersionCheck> byName(List<DerivedVersionCheck> checks) {
        return checks.stream().collect(Collectors.toMap(
                DerivedVersionCheck::name, Function.identity()));
    }

    private void writePackMcmeta(int major, int minor) throws IOException {
        writePackMcmeta(major, major, minor);
    }

    private void writePackMcmeta(int format, int rangeMajor, int rangeMinor) throws IOException {
        Files.writeString(emitted.resolve("pack.mcmeta"), String.format(
                "{\"pack\": {\"description\": \"d\", \"pack_format\": %d,"
                        + " \"min_format\": [%d, %d], \"max_format\": [%d, %d]}}",
                format, rangeMajor, rangeMinor, rangeMajor, rangeMinor));
    }

    private void writeFabricManifest(String minecraftDependency) throws IOException {
        Files.writeString(emitted.resolve("fabric.mod.json"), String.format(
                "{\"schemaVersion\": 1, \"id\": \"testmod\", \"depends\": {\"minecraft\": \"%s\"}}",
                minecraftDependency));
    }

    private void writeTomlManifest(String versionRange) throws IOException {
        Path manifest = emitted.resolve("META-INF/neoforge.mods.toml");
        Files.createDirectories(manifest.getParent());
        Files.writeString(manifest, String.format("""
                modLoader = "javafml"
                [[mods]]
                modId = "testmod"
                [[dependencies.testmod]]
                modId = "minecraft"
                type = "required"
                versionRange = "%s"
                """, versionRange));
    }
}
