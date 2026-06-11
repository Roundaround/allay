package me.roundaround.allay.dsl;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;

/**
 * Per-version metadata shared across every mod-hosting platform workflow
 * None of these are required — sensible defaults are derived
 * from the build context inside the publishing tasks themselves , so only exposes the property surface here.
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

    /**
     * Directory of per-version changelog files. Allay picks the one matching
     * the current {@code mod_version} — {@code {dir}/{mod_version}.md}
     * (also tried: {@code .markdown}, {@code .txt}, no extension), contents
     * used verbatim. Lower precedence than {@link #getChangelog()} and
     * {@link #getChangelogFile()}, so the per-version file is the convention
     * and the other two are overrides.
     */
    public abstract DirectoryProperty getChangelogDir();

    /**
     * Inline changelog as a list of entries, each rendered to a markdown
     * bullet ({@code "- {entry}"}). Highest-precedence changelog source. Set
     * directly ({@code changelog.set(listOf("Fixed X", "Added Y"))}) or via
     * the {@link #changelog(String...)} convenience.
     */
    public abstract ListProperty<String> getChangelog();

    public abstract Property<String> getVersionType();

    public abstract ListProperty<String> getGameVersions();

    /** Inclusive low MC id when a range was declared via {@link #minecraftVersions}. */
    public abstract Property<String> getMinecraftVersionRangeStart();

    /** Inclusive high MC id when a range was declared via {@link #minecraftVersions}. */
    public abstract Property<String> getMinecraftVersionRangeEnd();

    /**
     * Platform loader-compatibility list (Modrinth {@code loaders[]} / CF
     * modloader slugs), default the active loader. Override to advertise
     * extra-loader compatibility — e.g. a Fabric build that also runs on
     * Quilt: {@code loaders.set(listOf("fabric", "quilt"))}. Does NOT change
     * the version name, slug, or artifact id — those stay the active loader.
     */
    public abstract ListProperty<String> getLoaders();

    /**
     * Physical environment the mod supports, as one of Modrinth's nine named
     * {@link Environment} cases (default {@link Environment#CLIENT_AND_SERVER}).
     * Drives the CurseForge per-file environment ({@code Client} / {@code Server}).
     * {@code import me.roundaround.allay.dsl.Environment} then e.g.
     * {@code environment.set(Environment.SERVER_ONLY)}.
     */
    public abstract Property<Environment> getEnvironment();

    /**
     * Attach the sources JAR to the <strong>Modrinth / CurseForge</strong>
     * upload (default {@code false} — most mods ship sources only to Maven,
     * not as a download on the mod page). The <strong>Maven</strong>
     * publication ({@code publishLocal} / self-hosted) ALWAYS includes a
     * sources JAR regardless of this flag, so this controls only the
     * mod-hosting upload.
     */
    public abstract Property<Boolean> getSourcesJar();

    /**
     * Declare the compatible MC range with Kotlin's {@code ".."} syntax:
     * {@code minecraftVersions("26.1".."26.1.2")}. Both endpoints are
     * inclusive; the publishing tasks expand the in-between point releases
     * from the Mojang manifest so the jar attaches to every release in the
     * window, and render the title range as {@code "26.1-26.1.2"}.
     */
    public void minecraftVersions(kotlin.ranges.ClosedRange<String> range) {
        minecraftVersions(range.getStart(), range.getEndInclusive());
    }

    /** Declare the compatible MC range explicitly (both endpoints inclusive). */
    public void minecraftVersions(String startInclusive, String endInclusive) {
        getMinecraftVersionRangeStart().set(startInclusive);
        getMinecraftVersionRangeEnd().set(endInclusive);
    }

    /** Declare a single compatible MC version (equivalent to a one-element range). */
    public void minecraftVersions(String single) {
        minecraftVersions(single, single);
    }

    /** Convenience for {@link #getChangelog()}: {@code changelog("Fixed X", "Added Y")}. */
    public void changelog(String... entries) {
        getChangelog().set(java.util.List.of(entries));
    }

    /**
     * DSL hoist. Wires this extension's managed Properties to
     * default to {@code parent}'s values via {@link Property#convention}.
     * Every release knob set on the umbrella's {@code allay { release { … } }}
     * block flows into each loader subproject automatically.
     */
    public void inheritFrom(ReleaseExtension parent) {
        getDescriptionFile().convention(parent.getDescriptionFile());
        getChangelogFile().convention(parent.getChangelogFile());
        getChangelogDir().convention(parent.getChangelogDir());
        getChangelog().convention(parent.getChangelog());
        getVersionType().convention(parent.getVersionType());
        getGameVersions().convention(parent.getGameVersions());
        getMinecraftVersionRangeStart().convention(parent.getMinecraftVersionRangeStart());
        getMinecraftVersionRangeEnd().convention(parent.getMinecraftVersionRangeEnd());
        getLoaders().convention(parent.getLoaders());
        getEnvironment().convention(parent.getEnvironment());
        getSourcesJar().convention(parent.getSourcesJar());
    }
}
