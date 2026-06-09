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

        assertEquals(Set.of("P7dR8mSH"), ext.getDependencies().getRequired().get());
        assertEquals(Set.of("mOgUt4GM"), ext.getDependencies().getOptional().get());
        assertEquals(Set.of("badmod"), ext.getDependencies().getIncompatible().get());
        assertEquals(Set.of("library"), ext.getDependencies().getEmbedded().get());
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
                List.copyOf(ext.getDependencies().getRequired().get()));
    }

    @Test
    void getDependenciesAndActionShareSameInstance() {
        ModrinthExtension ext = newExtension();
        ext.getDependencies().required("a");
        ext.dependencies(deps -> deps.required("b"));

        assertTrue(ext.getDependencies().getRequired().get().contains("a"));
        assertTrue(ext.getDependencies().getRequired().get().contains("b"));
    }

    @Test
    void inheritFromPropagatesProjectIdAndDependencies() {
        ModrinthExtension parent = newExtension();
        ModrinthExtension child = newExtension();
        parent.getProjectId().set("examplemod");
        parent.dependencies(deps -> deps.required("fabric-api"));

        child.inheritFrom(parent);

        assertEquals("examplemod", child.getProjectId().get());
        assertEquals(Set.of("fabric-api"), child.getDependencies().getRequired().get());
    }

    @Test
    void inheritFromGivesAdditiveDependencySemantics() {
        ModrinthExtension parent = newExtension();
        ModrinthExtension child = newExtension();
        parent.dependencies(deps -> deps.required("fabric-api"));
        child.inheritFrom(parent);

        // Child adds AFTER inheriting → the umbrella's contribution
        // is preserved and the child's contribution is appended,
        // rather than the child's value replacing the convention.
        child.dependencies(deps -> deps.required("modmenu"));

        assertEquals(List.of("fabric-api", "modmenu"),
                List.copyOf(child.getDependencies().getRequired().get()),
                "umbrella's required-set + per-loader's required-set merge naturally");
    }

    @Test
    void inheritedDependenciesPropagateAllFourBuckets() {
        ModrinthExtension parent = newExtension();
        ModrinthExtension child = newExtension();
        parent.dependencies(deps -> {
            deps.required("req-parent");
            deps.optional("opt-parent");
            deps.incompatible("inc-parent");
            deps.embedded("emb-parent");
        });
        child.inheritFrom(parent);
        child.dependencies(deps -> {
            deps.required("req-child");
            deps.optional("opt-child");
            deps.incompatible("inc-child");
            deps.embedded("emb-child");
        });

        assertEquals(Set.of("req-parent", "req-child"),
                child.getDependencies().getRequired().get());
        assertEquals(Set.of("opt-parent", "opt-child"),
                child.getDependencies().getOptional().get());
        assertEquals(Set.of("inc-parent", "inc-child"),
                child.getDependencies().getIncompatible().get());
        assertEquals(Set.of("emb-parent", "emb-child"),
                child.getDependencies().getEmbedded().get());
    }

    @Test
    void explicitSetBeatsInheritedConvention() {
        ModrinthExtension parent = newExtension();
        ModrinthExtension child = newExtension();
        parent.dependencies(deps -> deps.required("fabric-api"));
        child.inheritFrom(parent);

        // Explicit .set(...) overrides the convention entirely —
        // standard Gradle Property semantics (convention override rules).
        child.getDependencies().getRequired().set(Set.of("modmenu"));

        assertEquals(Set.of("modmenu"), child.getDependencies().getRequired().get(),
                "child's explicit .set(...) wins over the inherited convention");
    }
}
