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
 * Allay-side knobs for the bundled-library pipeline (SPEC §4.1).
 *
 * <p>Library identity (which library the project consumes) is configured
 * via the {@code library_id} project property (see SPEC §3.2 and
 * {@link me.roundaround.allay.AllayProperties#libraryId}), <em>not</em>
 * a DSL field — the {@code {libId}Bundle} Gradle configuration must
 * exist by the time the consumer's {@code dependencies { … }} block
 * runs, which means it has to be created at plugin-apply, before the
 * DSL block evaluates. Property-derived identity threads through every
 * place the bundling pipeline emits a name (relocation source,
 * generated {@code BundleInfo} FQN, asset namespace, BOM coord).
 *
 * <p>This block carries the Allay-side knobs that ARE expressible
 * post-apply: {@code version} (which Allay turns into a BOM platform
 * dep on {@code {libId}Bundle}), {@code local} (exclusive Maven Local
 * content filter for {@code {libGroup}:{libId}-*}), and {@code perLoader}
 * (a dependency-substitution rule that rewrites
 * {@code {libGroup}:{libId}-{module}} → {@code {libGroup}:{libId}-{loader}-{module}}
 * at resolution time so consumer-declared deps stay loader-portable).
 *
 * <p>Module deps are declared by the consumer directly on the
 * {@code {libId}Bundle} configuration in the standard
 * {@code dependencies { … }} block; the library's published POMs
 * carry the inter-module graph, which Gradle resolves transitively.
 * The legacy {@code modules}/{@code moduleDependencies} fields are
 * retained for now so existing consumers don't break in a single step;
 * they will be removed in a follow-up commit.
 */
public abstract class LibraryExtension {

    @Inject
    public LibraryExtension() {
        getLocal().convention(false);
        getPerLoader().convention(false);
        getModuleDependencies().convention(Map.of());
    }

    /**
     * Library version (without the {@code +game-version} suffix). Allay
     * adds {@code {libGroup}:{libId}-bom:{version}+{minecraftVersion}}
     * as a {@code platform(...)} dep on {@code {libId}Bundle} so consumer
     * per-module deps don't need versions. A value ending in
     * {@code -SNAPSHOT} is treated as a snapshot.
     */
    public abstract Property<String> getVersion();

    /**
     * When {@code true}, Maven Local is consulted exclusively for
     * {@code {libGroup}:{libId}-*} (via an exclusive content filter so
     * other dependencies don't leak in). Default {@code false}.
     */
    public abstract Property<Boolean> getLocal();

    /**
     * When {@code true}, Allay registers a dependency-substitution rule
     * on {@code {libId}Bundle} that rewrites
     * {@code {libGroup}:{libId}-{module}} →
     * {@code {libGroup}:{libId}-{loader}-{module}} at resolution time.
     * Lets consumers in a multi-loader build write loader-portable coords
     * like {@code troveBundle("me.roundaround:trove-config-gui")}.
     * Default {@code false}.
     */
    public abstract Property<Boolean> getPerLoader();

    /**
     * @deprecated Legacy path — set {@code library_id} in
     * {@code gradle.properties} and declare module deps directly on the
     * {@code {libId}Bundle} configuration in {@code dependencies { … }}
     * instead. Will be removed once consumers have migrated.
     */
    @Deprecated
    public abstract SetProperty<String> getModules();

    /**
     * @deprecated Legacy path — module dep graph now flows from the
     * library's published POMs (the library declares inter-module deps
     * via {@code api(project(...))} so Gradle resolves the closure for
     * any consumer). Will be removed once consumers have migrated.
     */
    @Deprecated
    public abstract MapProperty<String, Set<String>> getModuleDependencies();

    /**
     * Library bundling is active when (a) the {@code library_id} property
     * is set (caller passes it in here so {@code LibraryExtension} stays
     * decoupled from {@code AllayProperties}), AND (b) {@code version} is
     * non-blank, AND (c) at least one entry-point dep exists — either via
     * the legacy {@code modules} field or by the consumer adding a dep on
     * {@code {libId}Bundle} elsewhere. The legacy-path check
     * (modules.isPresent && non-empty) approximates (c) for now; the
     * configuration-driven path is gated separately at the use site.
     */
    public boolean isActive(String libraryId) {
        return libraryId != null
                && !libraryId.isBlank()
                && getVersion().isPresent()
                && !getVersion().get().isBlank()
                && !getModules().get().isEmpty();
    }

    /**
     * The full library coordinate to resolve from a Maven repo:
     * {@code {version}+{minecraftVersion}}. Mirrors the consumer's
     * project version layout.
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
     *
     * @deprecated Legacy path — see {@link #getModules()}.
     */
    @Deprecated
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
     * given loader, computed against an externally-supplied identity
     * (parsed from the {@code library_id} property by the caller).
     *
     * @deprecated Legacy path — module deps are now declared by the
     * consumer on the {@code {libId}Bundle} configuration directly; this
     * helper exists so the legacy {@link #getModules()}-based flow can
     * still populate the configuration during the transition.
     */
    @Deprecated
    public List<String> resolvedArtifactIds(LibraryIdentity identity, String loaderId) {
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
