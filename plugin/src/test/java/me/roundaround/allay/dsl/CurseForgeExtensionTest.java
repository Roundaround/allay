package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class CurseForgeExtensionTest {

    private final Project project = ProjectBuilder.builder().build();

    private CurseForgeExtension newExtension() {
        return project.getObjects().newInstance(CurseForgeExtension.class);
    }

    @Test
    void projectIdUnsetByDefault() {
        CurseForgeExtension ext = newExtension();
        assertFalse(ext.getProjectId().isPresent());
    }

    @Test
    void projectIdIsNumeric() {
        CurseForgeExtension ext = newExtension();
        ext.getProjectId().set(306612);
        assertEquals(306612, ext.getProjectId().get());
    }

    @Test
    void dependenciesUseNumericIds() {
        CurseForgeExtension ext = newExtension();
        ext.dependencies(deps -> {
            deps.required(306612);
            deps.optional(123456);
        });

        assertEquals(Set.of(306612), ext.getDependencies().getRequired());
        assertEquals(Set.of(123456), ext.getDependencies().getOptional());
    }
}
