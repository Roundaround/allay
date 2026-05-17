package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;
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

        assertEquals(Set.of(306612), ext.getDependencies().getRequired().get());
        assertEquals(Set.of(123456), ext.getDependencies().getOptional().get());
    }

    @Test
    void inheritFromGivesAdditiveDependencySemantics() {
        CurseForgeExtension parent = newExtension();
        CurseForgeExtension child = newExtension();
        parent.getProjectId().set(306612);
        parent.dependencies(deps -> deps.required(111111));
        child.inheritFrom(parent);
        child.dependencies(deps -> deps.required(222222));

        assertEquals(306612, child.getProjectId().get());
        assertEquals(List.of(111111, 222222),
                List.copyOf(child.getDependencies().getRequired().get()),
                "umbrella + per-loader required-set contributions merge naturally");
    }
}
