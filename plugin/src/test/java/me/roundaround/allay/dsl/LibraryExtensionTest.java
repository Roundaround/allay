package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LibraryExtensionTest {

    private static final String ROUNDALIB = "me.roundaround:roundalib";
    private static final String TROVE = "me.roundaround:trove";

    private final Project project = ProjectBuilder.builder().build();

    private LibraryExtension newExtension() {
        return project.getObjects().newInstance(LibraryExtension.class);
    }

    @Test
    void defaultsAreInactiveSettings() {
        LibraryExtension ext = newExtension();
        assertEquals(false, ext.getLocal().get());
        assertEquals(false, ext.getPerLoader().get());
        assertEquals(Map.of(), ext.getModuleDependencies().get());
    }

    @Test
    void inactiveWhenLibraryIdMissing() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("1.0.0");
        ext.getModules().set(Set.of("core"));
        // library_id is the property gate — without it, no bundling regardless of DSL state.
        assertFalse(ext.isActive(null));
        assertFalse(ext.isActive(""));
        assertFalse(ext.isActive("   "));
    }

    @Test
    void inactiveWithOnlyLibraryId() {
        LibraryExtension ext = newExtension();
        assertFalse(ext.isActive(ROUNDALIB), "library_id alone isn't enough — version + modules also required");
    }

    @Test
    void inactiveWithOnlyVersion() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("1.0.0");
        assertFalse(ext.isActive(ROUNDALIB), "version alone isn't enough — modules must also be requested");
    }

    @Test
    void inactiveWithBlankVersion() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("   ");
        ext.getModules().set(Set.of("core"));
        assertFalse(ext.isActive(ROUNDALIB), "blank version doesn't activate");
    }

    @Test
    void activeWhenLibraryIdAndVersionAndModulesAllPresent() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("1.0.0");
        ext.getModules().set(Set.of("core"));
        assertTrue(ext.isActive(ROUNDALIB));
    }

    @Test
    void expandedModuleIdsClosesUnderDependencyGraph() {
        LibraryExtension ext = newExtension();
        ext.getModules().set(Set.of("config-gui"));
        ext.getModuleDependencies().set(Map.of(
                "config-gui", Set.of("config", "gui"),
                "config", Set.of("core"),
                "gui", Set.of("core")
        ));
        assertEquals(Set.of("config-gui", "config", "gui", "core"), ext.expandedModuleIds());
    }

    @Test
    void expandedModuleIdsPreservesRequestedDeclarationOrder() {
        LibraryExtension ext = newExtension();
        Set<String> requested = new LinkedHashSet<>();
        requested.add("gui");
        requested.add("config");
        ext.getModules().set(requested);
        ext.getModuleDependencies().set(Map.of(
                "gui", Set.of("core"),
                "config", Set.of("core")
        ));
        // requested first (in their order), then their deps once
        assertEquals(List.of("gui", "core", "config"), List.copyOf(ext.expandedModuleIds()));
    }

    @Test
    void expandedModuleIdsHandlesEmpty() {
        LibraryExtension ext = newExtension();
        assertEquals(Set.of(), ext.expandedModuleIds());
    }

    @Test
    void resolvedArtifactIdsSingleAxis() {
        LibraryExtension ext = newExtension();
        Set<String> requested = new LinkedHashSet<>();
        requested.add("core");
        requested.add("gui");
        ext.getModules().set(requested);
        // perLoader defaults false → loader segment omitted, even when loaderId is supplied
        LibraryIdentity identity = LibraryIdentity.parse(ROUNDALIB);
        assertEquals(List.of("roundalib-core", "roundalib-gui"),
                ext.resolvedArtifactIds(identity, "fabric"));
    }

    @Test
    void fullVersionAppendsMinecraftVersion() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("1.0.0");
        assertEquals("1.0.0+26.1", ext.fullVersion("26.1"));
    }

    @Test
    void fullVersionThrowsWhenVersionUnset() {
        LibraryExtension ext = newExtension();
        // version unset (not even a default) — calling fullVersion before
        // the consumer's library.version assignment is a programming error.
        assertThrows(IllegalStateException.class, () -> ext.fullVersion("26.1"));
    }

    @Test
    void fullVersionThrowsOnBlankVersion() {
        LibraryExtension ext = newExtension();
        ext.getVersion().set("   ");
        assertThrows(IllegalStateException.class, () -> ext.fullVersion("26.1"));
    }

    @Test
    void resolvedArtifactIdsPerLoaderAxis() {
        LibraryExtension ext = newExtension();
        ext.getPerLoader().set(true);
        Set<String> requested = new LinkedHashSet<>();
        requested.add("core");
        requested.add("config-gui");
        ext.getModules().set(requested);
        Set<String> configGuiDeps = new LinkedHashSet<>();
        configGuiDeps.add("config");
        configGuiDeps.add("gui");
        ext.getModuleDependencies().set(Map.of("config-gui", configGuiDeps));
        // Transitive expansion (config-gui → config + gui) + loader segment in each artifact id.
        LibraryIdentity identity = LibraryIdentity.parse(TROVE);
        assertEquals(
                List.of("trove-fabric-core", "trove-fabric-config-gui", "trove-fabric-config", "trove-fabric-gui"),
                ext.resolvedArtifactIds(identity, "fabric"));
    }
}
