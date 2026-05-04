package me.roundaround.allay.dsl;

import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;

import javax.inject.Inject;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * DSL block declaring a dependency on a bundled shared library
 * (SPEC §4.1).
 *
 * <p>The library identity (parsed from {@link #getCoordinates()} via
 * {@link LibraryIdentity}) is the single source of truth for every name
 * the bundling pipeline emits — Shadow relocation source, generated
 * {@code BundleInfo} FQN, asset namespace, bundle configuration name,
 * per-module artifact id. Originally hardcoded to
 * {@code me.roundaround:roundalib}; parameterized when ALLAY_CHANGES.md
 * surfaced the Trove requirements.
 *
 * <p>Activation requires both {@link #getVersion()} (non-blank) AND a
 * non-empty {@link #getModules()} — consumers must opt in explicitly.
 */
public abstract class LibraryExtension {

    @Inject
    public LibraryExtension() {
        getCoordinates().convention("me.roundaround:roundalib");
        getLocal().convention(false);
        getPerLoader().convention(false);
        getModuleDependencies().convention(Map.of());
    }

    /** Maven {@code group:id} prefix the library publishes under. */
    public abstract Property<String> getCoordinates();

    /**
     * Library version (without the {@code +game-version} suffix). A value
     * ending in {@code -SNAPSHOT} is treated as a snapshot.
     */
    public abstract Property<String> getVersion();

    /**
     * When {@code true}, Maven Local is consulted exclusively for this
     * library's modules. Default {@code false}.
     */
    public abstract Property<Boolean> getLocal();

    /**
     * When {@code true}, per-module artifact IDs include a loader segment
     * ({@code {libId}-{loader}-{module}}). Default {@code false} — the
     * historical single-axis layout.
     */
    public abstract Property<Boolean> getPerLoader();

    /** The set of opt-in module IDs (e.g. {@code "core"}, {@code "gui"}). */
    public abstract SetProperty<String> getModules();

    /**
     * Optional inter-module dependency map. Used by
     * {@link #expandedModuleIds()} to close the requested set under
     * transitive deps. Default empty.
     */
    public abstract MapProperty<String, Set<String>> getModuleDependencies();

    public boolean isActive() {
        return getVersion().isPresent()
                && !getVersion().get().isBlank()
                && !getModules().get().isEmpty();
    }

    /** Parses {@link #getCoordinates()} into a {@link LibraryIdentity}. */
    public LibraryIdentity getIdentity() {
        return LibraryIdentity.parse(getCoordinates().get());
    }

    /**
     * The full library coordinate to resolve from a Maven repo:
     * {@code {version}+{minecraftVersion}}. Mirrors the consumer's
     * project version layout — the library publishes the same
     * {@code mod_version+minecraft_version} suffix Allay-built
     * mods publish under.
     */
    public String fullVersion(String minecraftVersion) {
        if (!getVersion().isPresent() || getVersion().get().isBlank()) {
            throw new IllegalStateException(
                    "library.version must be set before resolving a full version");
        }
        return getVersion().get() + "+" + minecraftVersion;
    }

    /**
     * Closes {@link #getModules()} under {@link #getModuleDependencies()}
     * and returns the result in stable iteration order (declaration order
     * of requested modules, then their deps in declaration order).
     */
    public Set<String> expandedModuleIds() {
        Map<String, Set<String>> deps = getModuleDependencies().getOrElse(Map.of());
        Set<String> requested = getModules().getOrElse(Set.of());
        Set<String> result = new LinkedHashSet<>();
        for (String mod : requested) {
            collectTransitive(mod, deps, result);
        }
        return Collections.unmodifiableSet(result);
    }

    /**
     * Per-module artifact IDs the bundle resolution should fetch for the
     * given loader. Computed from the parsed identity, the
     * {@link #getPerLoader()} flag, and {@link #expandedModuleIds()}.
     */
    public List<String> resolvedArtifactIds(String loaderId) {
        LibraryIdentity identity = getIdentity();
        boolean perLoader = getPerLoader().getOrElse(false);
        return expandedModuleIds().stream()
                .map(mod -> identity.moduleArtifactId(mod, loaderId, perLoader))
                .collect(Collectors.toUnmodifiableList());
    }

    private static void collectTransitive(String mod, Map<String, Set<String>> deps, Set<String> out) {
        if (out.add(mod)) {
            for (String dep : deps.getOrDefault(mod, Set.of())) {
                collectTransitive(dep, deps, out);
            }
        }
    }
}
