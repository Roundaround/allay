package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LibraryExtensionTest {

    private final Project project = ProjectBuilder.builder().build();

    private LibraryExtension newExtension() {
        return project.getObjects().newInstance(LibraryExtension.class);
    }

    @Test
    void inactiveByDefault() {
        LibraryExtension ext = newExtension();
        assertFalse(ext.isActive(), "library starts inactive — consumer must opt in");
    }

    @Test
    void inactiveWithOnlyVersion() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("1.0.0");
        assertFalse(ext.isActive(), "version alone isn't enough — modules must also be requested");
    }

    @Test
    void inactiveWithBlankVersion() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("   ");
        ext.getModules().set(Set.of(LibModule.CORE));
        assertFalse(ext.isActive(), "blank version doesn't activate");
    }

    @Test
    void activeWhenVersionAndModulesBothPresent() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("1.0.0");
        ext.getModules().set(Set.of(LibModule.CORE));
        assertTrue(ext.isActive());
    }
}
