package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnnotationsExtensionTest {

    private final Project project = ProjectBuilder.builder().build();

    private AnnotationsExtension newExtension() {
        return project.getObjects().newInstance(AnnotationsExtension.class);
    }

    @Test
    void allEnabledByDefault() {
        AnnotationsExtension ext = newExtension();
        assertTrue(ext.isEnabled());
        assertTrue(ext.isEntrypointsEnabled());
        assertTrue(ext.isMixinsEnabled());
        assertTrue(ext.isInjectedInterfacesEnabled());
    }

    @Test
    void disablingParentDisablesAllChildrenEffectively() {
        AnnotationsExtension ext = newExtension();
        ext.getEnabled().set(false);

        assertFalse(ext.isEnabled());
        assertFalse(ext.isEntrypointsEnabled());
        assertFalse(ext.isMixinsEnabled());
        assertFalse(ext.isInjectedInterfacesEnabled());

        // Children's local flags are unchanged — only the effective state flipped.
        assertTrue(ext.getEntrypoints().getEnabled().get());
        assertTrue(ext.getMixins().getEnabled().get());
        assertTrue(ext.getInjectedInterfaces().getEnabled().get());
    }

    @Test
    void disablingAllChildrenDisablesParentEffectively() {
        AnnotationsExtension ext = newExtension();
        ext.getEntrypoints().getEnabled().set(false);
        ext.getMixins().getEnabled().set(false);
        ext.getInjectedInterfaces().getEnabled().set(false);

        assertFalse(ext.isEnabled(), "parent effective state goes false when all children are off");
    }

    @Test
    void disablingTwoChildrenKeepsThirdAndParentEffectivelyEnabled() {
        AnnotationsExtension ext = newExtension();
        ext.getEntrypoints().getEnabled().set(false);
        ext.getMixins().getEnabled().set(false);

        assertTrue(ext.isEnabled(), "parent stays effectively enabled while one child is on");
        assertFalse(ext.isEntrypointsEnabled());
        assertFalse(ext.isMixinsEnabled());
        assertTrue(ext.isInjectedInterfacesEnabled());
    }

    @Test
    void actionMethodsBindToInnerSubFeature() {
        AnnotationsExtension ext = newExtension();
        ext.entrypoints(sub -> sub.getEnabled().set(false));
        assertFalse(ext.isEntrypointsEnabled());
    }

    @Test
    void inheritFromPropagatesParentEnabledFlag() {
        AnnotationsExtension parent = newExtension();
        AnnotationsExtension child = newExtension();
        child.inheritFrom(parent);

        // Child mirrors parent default.
        assertTrue(child.isEnabled());

        // Parent flip propagates without re-wiring.
        parent.getEnabled().set(false);
        assertFalse(child.isEnabled(), "child enabled inherits parent's value");
    }

    @Test
    void inheritFromPropagatesEachChildEnabledFlag() {
        AnnotationsExtension parent = newExtension();
        AnnotationsExtension child = newExtension();
        child.inheritFrom(parent);

        parent.getEntrypoints().getEnabled().set(false);
        parent.getMixins().getEnabled().set(false);
        parent.getInjectedInterfaces().getEnabled().set(false);

        assertFalse(child.isEntrypointsEnabled());
        assertFalse(child.isMixinsEnabled());
        assertFalse(child.isInjectedInterfacesEnabled());
        assertFalse(child.isEnabled(),
                "child's all-children-off → parent-effectively-false propagation runs against the inherited child Properties");
    }

    @Test
    void childOverrideBeatsInheritedConvention() {
        AnnotationsExtension parent = newExtension();
        AnnotationsExtension child = newExtension();
        child.inheritFrom(parent);

        parent.getEntrypoints().getEnabled().set(false);
        // Child explicitly overrides — local set beats inherited convention.
        child.getEntrypoints().getEnabled().set(true);

        assertTrue(child.isEntrypointsEnabled(),
                "child's local override on entrypoints beats parent's disable");
    }
}
