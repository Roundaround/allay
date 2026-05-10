package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LibraryExtensionTest {

    private static final String ROUNDALIB = "me.roundaround:roundalib";

    private final Project project = ProjectBuilder.builder().build();

    private LibraryExtension newExtension() {
        return project.getObjects().newInstance(LibraryExtension.class);
    }

    @Test
    void defaultsAreInactiveSettings() {
        LibraryExtension ext = newExtension();
        assertEquals(false, ext.getPerLoader().get());
    }

    @Test
    void inactiveWhenLibraryIdMissing() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("1.0.0");
        // library_id is the property gate — without it, no bundling regardless of DSL state.
        assertFalse(ext.isActive(null));
        assertFalse(ext.isActive(""));
        assertFalse(ext.isActive("   "));
    }

    @Test
    void inactiveWithOnlyLibraryId() {
        LibraryExtension ext = newExtension();
        assertFalse(ext.isActive(ROUNDALIB),
                "library_id alone isn't enough — version must also be set");
    }

    @Test
    void inactiveWithBlankVersion() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("   ");
        assertFalse(ext.isActive(ROUNDALIB), "blank version doesn't activate");
    }

    @Test
    void activeWhenLibraryIdAndVersionBothPresent() {
        // No modules requirement post-A5 — module deps are declared on
        // {libId}Bundle by the consumer's standard `dependencies { … }`
        // block; isActive predicates over the Allay-side knobs only.
        LibraryExtension ext = newExtension();
        ext.getVersion().set("1.0.0");
        assertTrue(ext.isActive(ROUNDALIB));
    }

    @Test
    void fullVersionAppendsMinecraftVersion() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("1.0.0");
        assertEquals("1.0.0+26.1", ext.fullVersion("26.1"));
    }

    @Test
    void fullVersionThrowsWhenVersionUnset() {
        LibraryExtension ext = newExtension();
        // version unset (no default) — calling fullVersion before the
        // consumer's library.version assignment is a programming error.
        assertThrows(IllegalStateException.class, () -> ext.fullVersion("26.1"));
    }

    @Test
    void fullVersionThrowsOnBlankVersion() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("   ");
        assertThrows(IllegalStateException.class, () -> ext.fullVersion("26.1"));
    }
}
