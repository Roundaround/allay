package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModrinthExtensionTest {

    private final Project project = ProjectBuilder.builder().build();

    private ModrinthExtension newExtension() {
        return project.getObjects().newInstance(ModrinthExtension.class);
    }

    @Test
    void projectIdUnsetByDefault() {
        ModrinthExtension ext = newExtension();
        assertFalse(ext.getProjectId().isPresent());
    }

    @Test
    void projectIdAcceptsSlugOrNumericString() {
        ModrinthExtension ext = newExtension();
        ext.getProjectId().set("fabric-api");
        assertEquals("fabric-api", ext.getProjectId().get());
        ext.getProjectId().set("123456");
        assertEquals("123456", ext.getProjectId().get());
    }

    @Test
    void dependenciesActionBindsToInner() {
        ModrinthExtension ext = newExtension();
        ext.dependencies(deps -> {
            deps.required("P7dR8mSH");
            deps.optional("mOgUt4GM");
            deps.incompatible("badmod");
            deps.embedded("library");
        });

        assertEquals(Set.of("P7dR8mSH"), ext.getDependencies().getRequired());
        assertEquals(Set.of("mOgUt4GM"), ext.getDependencies().getOptional());
        assertEquals(Set.of("badmod"), ext.getDependencies().getIncompatible());
        assertEquals(Set.of("library"), ext.getDependencies().getEmbedded());
    }

    @Test
    void dependenciesPreserveDeclarationOrder() {
        ModrinthExtension ext = newExtension();
        ext.dependencies(deps -> {
            deps.required("first");
            deps.required("second");
            deps.required("third");
        });

        assertEquals(List.of("first", "second", "third"),
                List.copyOf(ext.getDependencies().getRequired()));
    }

    @Test
    void getDependenciesAndActionShareSameInstance() {
        ModrinthExtension ext = newExtension();
        ext.getDependencies().required("a");
        ext.dependencies(deps -> deps.required("b"));

        assertTrue(ext.getDependencies().getRequired().contains("a"));
        assertTrue(ext.getDependencies().getRequired().contains("b"));
    }
}
