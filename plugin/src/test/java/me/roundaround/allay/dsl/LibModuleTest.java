package me.roundaround.allay.dsl;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LibModuleTest {

    @Test
    void hasMixinsFlagMatchesLibraryReality() {
        // Mirrors the predecessor — only CORE and GUI ship mixins. Used by
        // the annotation scanner to skip mixin scans on modules that have none.
        assertTrue(LibModule.CORE.hasMixins());
        assertTrue(LibModule.GUI.hasMixins());

        assertFalse(LibModule.OBSERVABLES.hasMixins());
        assertFalse(LibModule.CONFIG.hasMixins());
        assertFalse(LibModule.CONFIG_GUI.hasMixins());
        assertFalse(LibModule.NETWORK.hasMixins());
    }

    @Test
    void artifactIdsMatchPublishedNames() {
        assertEquals("roundalib", LibModule.CORE.artifactId());
        assertEquals("roundalib-observables", LibModule.OBSERVABLES.artifactId());
        assertEquals("roundalib-gui", LibModule.GUI.artifactId());
        assertEquals("roundalib-config", LibModule.CONFIG.artifactId());
        assertEquals("roundalib-config-gui", LibModule.CONFIG_GUI.artifactId());
        assertEquals("roundalib-network", LibModule.NETWORK.artifactId());
    }

    @Test
    void expandIdsReturnsRequestedModulesWhenNoTransitiveDeps() {
        // Current modules declare no LibModule-level deps (Maven POMs handle
        // transitive artifact resolution). expandIds is therefore an
        // identity over the artifact-id projection, but the mechanism is
        // exercised so a future module that adds deps will be covered.
        Set<String> ids = LibModule.expandIds(Set.of(LibModule.GUI, LibModule.CORE));
        assertEquals(Set.of("roundalib-gui", "roundalib"), ids);
    }

    @Test
    void expandIdsPreservesDeclarationOrder() {
        // EnumSet/Set.of don't guarantee iteration order, so request modules
        // via a LinkedHashSet to make the input order deterministic.
        Set<LibModule> requested = new LinkedHashSet<>();
        requested.add(LibModule.GUI);
        requested.add(LibModule.CORE);

        assertEquals(List.of("roundalib-gui", "roundalib"),
                List.copyOf(LibModule.expandIds(requested)));
    }

    @Test
    void expandIdsOnEmptyReturnsEmpty() {
        assertEquals(Set.of(), LibModule.expandIds(Set.of()));
    }
}
