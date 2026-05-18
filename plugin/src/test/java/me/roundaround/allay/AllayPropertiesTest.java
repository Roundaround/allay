package me.roundaround.allay;

import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ProjectBuilder is a lightweight test fixture that does NOT load
 * gradle.properties from disk, so anything that requires real properties to
 * be present (the happy-path validateRequired check, fullVersion, etc.) is
 * verified end-to-end by the Phase 2 functional test instead. These tests
 * cover only behavior that ProjectBuilder can faithfully reproduce.
 */
class AllayPropertiesTest {

    @TempDir
    File projectDir;

    @Test
    void validateRequiredListsEveryMissingProperty() {
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build();
        AllayProperties props = AllayProperties.read(project);

        GradleException ex = assertThrows(GradleException.class, props::validateRequired);
        for (String required : new String[]{"group_id", "mod_id", "mod_version", "minecraft_version", "loader_version"}) {
            assertTrue(ex.getMessage().contains(required),
                    "validateRequired error should mention " + required + ": " + ex.getMessage());
        }
    }

    @Test
    void optionalsExposeDocumentedDefaults() {
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build();
        AllayProperties props = AllayProperties.read(project);

        assertEquals("fabric", props.loader.get(),
                "loader defaults to fabric to preserve historical single-loader behavior");
        assertEquals(false, props.allayDisabled.get());
        assertEquals(25, props.javaVersion.get());
        assertEquals(false, props.modMenuCompileOnly.get());
        assertEquals(false, props.initLoaderTesting.get());
        assertEquals(true, props.allayPluginMavenLocal.get());
        assertEquals(false, props.allayPluginSnapshot.get());

        assertFalse(props.fabricVersion.isPresent());
        assertFalse(props.modMenuVersion.isPresent());
        assertFalse(props.qslVersion.isPresent());
        assertFalse(props.jetbrainsAnnotations.isPresent());
        assertFalse(props.modrinthToken.isPresent());
        assertFalse(props.curseforgeToken.isPresent());
        assertFalse(props.hasMavenCredentials());
    }

    @Test
    void resolvedAccessorsExpandLatestSentinelAgainstCuratedTable() throws Exception {
        writeProperties(
                "minecraft_version=26.1",
                "loader=fabric",
                "loader_version=latest",
                "fabric_version=latest",
                "mod_menu_version=latest");
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build();
        AllayProperties props = AllayProperties.read(project);

        // Raw fields carry the verbatim property — sentinel and all.
        assertEquals("latest", props.loaderVersion.get());
        assertEquals("latest", props.fabricVersion.get());
        assertEquals("latest", props.modMenuVersion.get());

        // Resolved accessors expand against the curated table — same
        // values VersionDefaultsTest pins independently, exercised
        // through the full Provider chain here so the .map() wiring is
        // covered.
        assertEquals("0.18.5", props.resolvedLoaderVersion().get());
        assertEquals("0.148.0+26.1.2", props.resolvedFabricVersion().get());
        assertEquals("18.0.0-alpha.8", props.resolvedModMenuVersion().get());
    }

    @Test
    void resolvedLoaderVersionRespectsActiveLoader() throws Exception {
        writeProperties(
                "minecraft_version=26.1",
                "loader=neoforge",
                "loader_version=latest");
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build();
        AllayProperties props = AllayProperties.read(project);

        assertEquals("26.1.2.41-beta", props.resolvedLoaderVersion().get(),
                "loader_version=latest should pull the NeoForge value when loader=neoforge");
    }

    @Test
    void resolvedAccessorsPassThroughExplicitVersions() throws Exception {
        writeProperties(
                "minecraft_version=26.1",
                "loader=fabric",
                "loader_version=0.99.0-custom",
                "fabric_version=0.500.0+26.1.99",
                "mod_menu_version=99.0.0");
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build();
        AllayProperties props = AllayProperties.read(project);

        // Non-sentinel values are passed through verbatim — the resolver
        // never fires.
        assertEquals("0.99.0-custom", props.resolvedLoaderVersion().get());
        assertEquals("0.500.0+26.1.99", props.resolvedFabricVersion().get());
        assertEquals("99.0.0", props.resolvedModMenuVersion().get());
    }

    @Test
    void resolvedLoaderVersionOnUnknownMinecraftVersionFailsWithActionableMessage() throws Exception {
        writeProperties(
                "minecraft_version=99.99",
                "loader=fabric",
                "loader_version=latest");
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build();
        AllayProperties props = AllayProperties.read(project);

        GradleException ex = assertThrows(GradleException.class,
                () -> props.resolvedLoaderVersion().get());
        assertTrue(ex.getMessage().contains("99.99"),
                "error must echo the offending minecraft_version: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("Known versions"),
                "error must list known versions so the user can pick one: " + ex.getMessage());
    }

    @Test
    void validateRequiredKeepsItsAllAtOnceContractWithLatestSentinelInPlay() throws Exception {
        // The raw `loaderVersion` field stays as a plain property Provider
        // (no .map() sentinel transformation) so validateRequired's
        // .isPresent() check doesn't force a curated-table lookup that
        // might fail before the OTHER missing required properties get
        // listed. The user's UX guarantee: "missing properties are
        // surfaced ALL at once, not one at a time" survives AL-010.
        writeProperties("loader_version=latest");
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build();
        AllayProperties props = AllayProperties.read(project);

        GradleException ex = assertThrows(GradleException.class, props::validateRequired);
        // Every other required property still flagged — loader_version is
        // not in the missing list (because raw .isPresent() returns true
        // for any non-null value, including the sentinel).
        for (String required : new String[]{"group_id", "mod_id", "mod_version", "minecraft_version"}) {
            assertTrue(ex.getMessage().contains(required),
                    "validateRequired error should still mention " + required + ": " + ex.getMessage());
        }
        assertFalse(ex.getMessage().contains("loader_version"),
                "loader_version=latest counts as present even though the curated lookup hasn't fired: "
                        + ex.getMessage());
    }

    @Test
    void resolvedLoaderVersionWithoutMinecraftVersionFailsActionably() throws Exception {
        // Sentinel set without the prerequisite minecraft_version — the
        // resolved accessor must name BOTH knobs in its error so the user
        // knows which to fix.
        writeProperties("loader_version=latest");
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build();
        AllayProperties props = AllayProperties.read(project);

        GradleException ex = assertThrows(GradleException.class,
                () -> props.resolvedLoaderVersion().get());
        assertTrue(ex.getMessage().contains("minecraft_version"),
                "error must name the prerequisite property: " + ex.getMessage());
    }

    @Test
    void loaderNeutralRelaxesLoaderVersionRequirement() throws Exception {
        // TR-003 loader-neutral library mode: a subproject that publishes a
        // loader-neutral JAR has no loader axis to pin, so loader_version is
        // not required. The other four required properties still are.
        writeProperties(
                "group_id=me.roundaround",
                "mod_id=trove-common",
                "mod_version=5.0.0",
                "minecraft_version=26.1",
                "loader_neutral=true");
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build();
        AllayProperties props = AllayProperties.read(project);

        assertTrue(props.loaderNeutral.get(), "loader_neutral=true should parse as true");

        // Should NOT throw — loader_version is the only required property
        // omitted, and loader_neutral=true relaxes its requirement.
        props.validateRequired();
    }

    @Test
    void loaderNeutralStillFailsOnOtherMissingRequiredProperties() throws Exception {
        // loader_neutral relaxes loader_version ONLY. The other four required
        // properties (group_id, mod_id, mod_version, minecraft_version) are
        // still required; the all-at-once-listing contract is preserved.
        writeProperties("loader_neutral=true");
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build();
        AllayProperties props = AllayProperties.read(project);

        GradleException ex = assertThrows(GradleException.class, props::validateRequired);
        for (String required : new String[]{"group_id", "mod_id", "mod_version", "minecraft_version"}) {
            assertTrue(ex.getMessage().contains(required),
                    "validateRequired error should still mention " + required + ": " + ex.getMessage());
        }
        assertFalse(ex.getMessage().contains("loader_version"),
                "loader_neutral=true should suppress the loader_version requirement: " + ex.getMessage());
    }

    @Test
    void loaderNeutralDefaultsFalse() {
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build();
        AllayProperties props = AllayProperties.read(project);

        assertEquals(false, props.loaderNeutral.get(),
                "loader_neutral defaults to false so existing per-loader subprojects keep their behavior");
    }

    private void writeProperties(String... lines) throws Exception {
        File file = new File(projectDir, "gradle.properties");
        Files.writeString(file.toPath(), String.join(System.lineSeparator(), lines));
    }
}
