package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AllayExtensionTest {

    private final Project project = ProjectBuilder.builder().build();

    private AllayExtension newExtension() {
        return project.getObjects().newInstance(AllayExtension.class);
    }

    @Test
    void identityPropertiesUnsetByDefault() {
        AllayExtension ext = newExtension();
        assertFalse(ext.getDescription().isPresent());
        assertTrue(ext.getAuthors().get().isEmpty(),
                "authors defaults to an empty list (Gradle ListProperty default)");
        assertFalse(ext.getRepository().isPresent());
    }

    @Test
    void identityPropertiesSettableDirectly() {
        AllayExtension ext = newExtension();
        ext.getDescription().set("A cool mod.");
        ext.getAuthors().set(List.of("Alice", "Bob"));
        ext.getRepository().set("https://github.com/example/repo");

        assertEquals("A cool mod.", ext.getDescription().get());
        assertEquals(List.of("Alice", "Bob"), ext.getAuthors().get());
        assertEquals("https://github.com/example/repo", ext.getRepository().get());
    }

    @Test
    void inheritFromPropagatesDescriptionAuthorsRepository() {
        AllayExtension parent = newExtension();
        AllayExtension child = newExtension();
        parent.getDescription().set("Parent description.");
        parent.getAuthors().set(List.of("Alice", "Bob"));
        parent.getRepository().set("https://github.com/umbrella/repo");

        child.inheritFrom(parent);

        assertEquals("Parent description.", child.getDescription().get());
        assertEquals(List.of("Alice", "Bob"), child.getAuthors().get());
        assertEquals("https://github.com/umbrella/repo", child.getRepository().get());
    }

    @Test
    void inheritedPropertiesOverriddenByChildExplicitSet() {
        AllayExtension parent = newExtension();
        AllayExtension child = newExtension();
        parent.getDescription().set("Parent description.");
        parent.getRepository().set("https://github.com/umbrella/repo");

        child.inheritFrom(parent);
        child.getDescription().set("Child override.");

        // Child's explicit .set wins over the inherited convention.
        assertEquals("Child override.", child.getDescription().get());
        // Repository still flows from parent — convention is per-property.
        assertEquals("https://github.com/umbrella/repo", child.getRepository().get());
    }

    @Test
    void configureForLibraryFlagsDefaultFalseFlipsOnCall() {
        AllayExtension ext = newExtension();
        assertFalse(ext.isConfiguredForLibrary(),
                "library-mode flag defaults to false (consumer-mod path)");
        assertFalse(ext.isConfiguredForLoaderNeutralLibrary(),
                "loader-neutral library-mode flag defaults to false (TR-003)");

        ext.configureForLibrary();
        assertTrue(ext.isConfiguredForLibrary(),
                "configureForLibrary() sets the flag");
        assertFalse(ext.isConfiguredForLoaderNeutralLibrary(),
                "configureForLibrary() does NOT touch the loader-neutral flag — they're independent");

        AllayExtension neutralExt = newExtension();
        neutralExt.configureForLoaderNeutralLibrary();
        assertTrue(neutralExt.isConfiguredForLoaderNeutralLibrary(),
                "configureForLoaderNeutralLibrary() sets the loader-neutral flag (TR-003)");
        assertFalse(neutralExt.isConfiguredForLibrary(),
                "configureForLoaderNeutralLibrary() does NOT touch the per-loader library flag");
    }

    @Test
    void inheritFromWithUnsetParentLeavesChildUnsetToo() {
        // The parent's properties are unset (not present). The child's
        // .convention(parent) wires a Provider that resolves to "not
        // present" when queried, so the child's Property stays unset.
        AllayExtension parent = newExtension();
        AllayExtension child = newExtension();
        child.inheritFrom(parent);

        assertFalse(child.getDescription().isPresent(),
                "child inherits parent's absence — no value propagates");
        assertTrue(child.getAuthors().get().isEmpty(),
                "ListProperty default is empty when parent didn't set one");
        assertFalse(child.getRepository().isPresent());
    }
}
