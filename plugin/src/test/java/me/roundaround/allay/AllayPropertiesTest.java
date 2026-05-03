package me.roundaround.allay;

import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;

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
        assertEquals("", props.activeVariant.get());

        assertFalse(props.fabricVersion.isPresent());
        assertFalse(props.modMenuVersion.isPresent());
        assertFalse(props.devLoginVersion.isPresent());
        assertFalse(props.qslVersion.isPresent());
        assertFalse(props.jetbrainsAnnotations.isPresent());
        assertFalse(props.modrinthToken.isPresent());
        assertFalse(props.curseforgeToken.isPresent());
        assertFalse(props.hasMavenCredentials());
    }
}
