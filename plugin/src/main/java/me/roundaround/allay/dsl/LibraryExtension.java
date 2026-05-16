package me.roundaround.allay.dsl;

import org.gradle.api.provider.Property;

import javax.inject.Inject;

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
 * dep on {@code {libId}Bundle}) and {@code perLoader} (a dependency-
 * substitution rule that rewrites
 * {@code {libGroup}:{libId}-{module}} → {@code {libGroup}:{libId}-{loader}-{module}}
 * at resolution time so consumer-declared deps stay loader-portable).
 * Where the library actually resolves from — Maven Central, Maven Local,
 * a private mirror — is the consumer's call via the standard
 * {@code repositories { … }} block; Allay does not pin a repo for
 * the library.
 *
 * <p>Module deps are declared by the consumer directly on the
 * {@code {libId}Bundle} configuration in the standard
 * {@code dependencies { … }} block; the library's published POMs
 * carry the inter-module graph, which Gradle resolves transitively.
 */
public abstract class LibraryExtension {

    @Inject
    public LibraryExtension() {
        getPerLoader().convention(false);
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
     * When {@code true}, Allay registers a dependency-substitution rule
     * on {@code {libId}Bundle} that rewrites
     * {@code {libGroup}:{libId}-{module}} →
     * {@code {libGroup}:{libId}-{loader}-{module}} at resolution time.
     * Lets consumers in a multi-loader build write loader-portable coords
     * like {@code troveBundle("me.roundaround:trove-config-gui")} and
     * the active loader's variant is selected automatically.
     * Default {@code false}.
     */
    public abstract Property<Boolean> getPerLoader();

    /**
     * Library bundling is active when (a) the {@code library_id} property
     * is set (caller passes it in here so {@code LibraryExtension} stays
     * decoupled from {@code AllayProperties}), AND (b) {@code version} is
     * non-blank. Module-level dep declarations live on the
     * {@code {libId}Bundle} configuration in
     * {@code dependencies { … }}; whether the consumer actually declared
     * any deps there is not part of the activation predicate — an active-
     * but-empty bundle is a harmless no-op.
     */
    public boolean isActive(String libraryId) {
        return libraryId != null
                && !libraryId.isBlank()
                && getVersion().isPresent()
                && !getVersion().get().isBlank();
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
     * AL-001 DSL hoist. Wires this extension's managed Properties to
     * default to {@code parent}'s values via {@link Property#convention}.
     * Each call propagates the Provider, not the eagerly-resolved value —
     * if the umbrella's {@code allay { library { … } }} block hasn't run
     * yet when this method is invoked, the convention still resolves
     * correctly later because Gradle evaluates Providers lazily.
     */
    public void inheritFrom(LibraryExtension parent) {
        getVersion().convention(parent.getVersion());
        // Replaces the constructor's own convention(false) — when parent
        // hasn't set perLoader either, parent's own convention(false) is
        // what gets propagated, so the documented default still holds.
        getPerLoader().convention(parent.getPerLoader());
    }
}
