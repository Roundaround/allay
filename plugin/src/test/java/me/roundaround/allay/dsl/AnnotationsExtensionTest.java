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
        ext.setEnabled(false);

        assertFalse(ext.isEnabled());
        assertFalse(ext.isEntrypointsEnabled());
        assertFalse(ext.isMixinsEnabled());
        assertFalse(ext.isInjectedInterfacesEnabled());

        // Children's local flags are unchanged — only the effective state flipped.
        assertTrue(ext.getEntrypoints().isEnabled());
        assertTrue(ext.getMixins().isEnabled());
        assertTrue(ext.getInjectedInterfaces().isEnabled());
    }

    @Test
    void disablingAllChildrenDisablesParentEffectively() {
        AnnotationsExtension ext = newExtension();
        ext.getEntrypoints().setEnabled(false);
        ext.getMixins().setEnabled(false);
        ext.getInjectedInterfaces().setEnabled(false);

        assertFalse(ext.isEnabled(), "parent effective state goes false when all children are off");
    }

    @Test
    void disablingTwoChildrenKeepsThirdAndParentEffectivelyEnabled() {
        AnnotationsExtension ext = newExtension();
        ext.getEntrypoints().setEnabled(false);
        ext.getMixins().setEnabled(false);

        assertTrue(ext.isEnabled(), "parent stays effectively enabled while one child is on");
        assertFalse(ext.isEntrypointsEnabled());
        assertFalse(ext.isMixinsEnabled());
        assertTrue(ext.isInjectedInterfacesEnabled());
    }

    @Test
    void actionMethodsBindToInnerSubFeature() {
        AnnotationsExtension ext = newExtension();
        ext.entrypoints(sub -> sub.setEnabled(false));
        assertFalse(ext.isEntrypointsEnabled());
    }
}
