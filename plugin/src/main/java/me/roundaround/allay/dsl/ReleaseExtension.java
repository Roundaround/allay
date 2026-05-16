package me.roundaround.allay.dsl;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;

/**
 * Per-version metadata shared across every mod-hosting platform workflow
 * (SPEC §4.8). None of these are required — sensible defaults are derived
 * from the build context inside the publishing tasks themselves (Phase 14
 * / Phase 15), so Phase 3 only exposes the property surface here.
 *
 * <p>Defaults that depend on project state (description/changelog file
 * resolution, version type inference from {@code mod_version}, loader and
 * game-version derivation) live in the consuming task, not on the
 * property's {@code .convention(...)} — convention setters only see static
 * defaults at construction time, and these defaults need to read other
 * properties.
 */
public abstract class ReleaseExtension {

    public abstract RegularFileProperty getDescriptionFile();

    public abstract RegularFileProperty getChangelogFile();

    public abstract Property<String> getVersionType();

    public abstract ListProperty<String> getGameVersions();

    public abstract ListProperty<String> getLoaders();

    public abstract Property<Boolean> getSourcesJar();

    /**
     * AL-001 DSL hoist. Wires this extension's managed Properties to
     * default to {@code parent}'s values via {@link Property#convention}.
     * All six fields are managed, so every release knob set on the
     * umbrella's {@code allay { release { … } }} block flows into each
     * loader subproject automatically.
     */
    public void inheritFrom(ReleaseExtension parent) {
        getDescriptionFile().convention(parent.getDescriptionFile());
        getChangelogFile().convention(parent.getChangelogFile());
        getVersionType().convention(parent.getVersionType());
        getGameVersions().convention(parent.getGameVersions());
        getLoaders().convention(parent.getLoaders());
        getSourcesJar().convention(parent.getSourcesJar());
    }
}
