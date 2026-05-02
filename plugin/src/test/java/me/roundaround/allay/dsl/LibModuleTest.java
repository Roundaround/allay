package me.roundaround.allay.dsl;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LibModuleTest {

    @Test
    void expandIdsClosesOverDependencyGraph() {
        Set<String> ids = LibModule.expandIds(Set.of(LibModule.GUI));
        assertTrue(ids.contains(LibModule.GUI.artifactId()), "GUI is in the result");
        assertTrue(ids.contains(LibModule.CORE.artifactId()), "CORE is pulled in transitively");
    }

    @Test
    void expandIdsHandlesDirectModuleWithoutDuplicating() {
        Set<String> ids = LibModule.expandIds(Set.of(LibModule.CORE, LibModule.GUI));
        assertEquals(2, ids.size(), "CORE should not appear twice when both requested");
    }

    @Test
    void expandIdsPreservesDeclarationOrder() {
        // Declaration order in the enum: CORE first, GUI second.
        Set<String> ids = new LinkedHashSet<>(LibModule.expandIds(Set.of(LibModule.GUI)));
        assertEquals(List.of(LibModule.GUI.artifactId(), LibModule.CORE.artifactId()),
                List.copyOf(ids),
                "Order is collection-of-requested first, then their deps in declaration order");
    }

    @Test
    void expandIdsOnEmptyReturnsEmpty() {
        assertEquals(Set.of(), LibModule.expandIds(Set.of()));
    }
}
