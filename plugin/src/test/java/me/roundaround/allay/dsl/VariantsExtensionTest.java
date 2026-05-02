package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VariantsExtensionTest {

    private final Project project = ProjectBuilder.builder().build();

    private VariantsExtension newExtension() {
        return project.getObjects().newInstance(VariantsExtension.class);
    }

    @Test
    void createAddsNamesInDeclarationOrder() {
        VariantsExtension ext = newExtension();
        ext.create("ALPHA", "BETA", "GAMMA");
        assertEquals(List.of("ALPHA", "BETA", "GAMMA"), List.copyOf(ext.getNames()));
    }

    @Test
    void createSilentlyFiltersBaseNullAndBlank() {
        VariantsExtension ext = newExtension();
        ext.create("ALPHA", "BASE", "BETA", "", "   ", null);
        assertEquals(Set.of("ALPHA", "BETA"), ext.getNames());
    }

    @Test
    void createIsCaseSensitive() {
        VariantsExtension ext = newExtension();
        ext.create("base", "Base", "BASE");
        // Only "BASE" is filtered — case-sensitive comparison per spec.
        assertEquals(Set.of("base", "Base"), ext.getNames());
    }

    @Test
    void clearWipesNames() {
        VariantsExtension ext = newExtension();
        ext.create("ALPHA");
        ext.clear();
        assertFalse(ext.hasUserVariants());
        assertEquals(Set.of(), ext.getNames());
    }

    @Test
    void hasUserVariantsTracksNonEmpty() {
        VariantsExtension ext = newExtension();
        assertFalse(ext.hasUserVariants());
        ext.create("ALPHA");
        assertTrue(ext.hasUserVariants());
    }
}
