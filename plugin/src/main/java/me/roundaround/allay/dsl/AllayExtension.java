package me.roundaround.allay.dsl;

import org.gradle.api.Action;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;

import javax.inject.Inject;

/**
 * Top-level {@code allay { … }} DSL block. Aggregates every sub-extension,
 * exposes the {@link #libraryMode()} flag, and carries three identity-level
 * mod-metadata properties ({@link #getDescription() description},
 * {@link #getAuthors() authors}, {@link #getRepository() repository}) that
 * the per-loader {@link me.roundaround.allay.resources.ManifestPatcher}
 * writes into the loader's manifest. Hoisting these to the umbrella
 * eliminates the per-loader copy of identical strings that every
 * multi-loader consumer used to hand-author across
 * {@code fabric.mod.json} / {@code neoforge.mods.toml} / {@code mods.toml}.
 *
 * <p>Allay retired the {@code library { … }} sub-block entirely. Library
 * bundling is now consumer-driven through standard Gradle dependency
 * declarations on the literal {@code libBundle} configuration (created by
 * {@link me.roundaround.allay.config.LibraryBundleConfigurator}); per-library
 * identity is derived from each resolved artifact's
 * {@link org.gradle.api.artifacts.ModuleVersionIdentifier} at task time.
 * No project properties, no DSL block.
 *
 * <p>Sub-extensions are constructed via {@link ObjectFactory#newInstance}
 * so each one participates in Gradle's managed-type machinery (Property
 * injection, configuration-cache serialization, etc.). The three
 * top-level metadata Properties are created the same way via
 * {@link ObjectFactory#property} / {@link ObjectFactory#listProperty} —
 * managed getters on the (concrete) {@code AllayExtension} class itself
 * are not viable since Gradle's class generator rejects abstract
 * {@code Property<T>} getters on a class whose {@code @Inject}
 * constructor takes parameters, matching the implementation footnote on
 * {@link AnnotationsExtension}.
 */
public abstract class AllayExtension {

    private final ConstantsExtension constants;
    private final AnnotationsExtension annotations;
    private final DatagenExtension datagen;
    private final GameTestExtension gametest;
    private final ModrinthExtension modrinth;
    private final CurseForgeExtension curseforge;
    private final ReleaseExtension release;

    private final Property<String> license;
    private final Property<String> displayName;
    private final Property<String> description;
    private final ListProperty<String> authors;
    private final Property<String> repository;
    private final Property<String> homepage;
    private final Property<String> issues;
    private final Property<String> icon;
    private final Property<String> logoFile;
    private final Property<String> requiredSide;
    private final Property<String> archivesSuffix;
    private final Property<String> commonSourcesDir;
    private final ListProperty<String> publishLoaderOrder;

    private boolean libraryMode = false;
    private boolean loaderNeutralLibraryMode = false;

    @Inject
    public AllayExtension(ObjectFactory objects) {
        this.constants = objects.newInstance(ConstantsExtension.class);
        this.annotations = objects.newInstance(AnnotationsExtension.class);
        this.datagen = objects.newInstance(DatagenExtension.class);
        this.gametest = objects.newInstance(GameTestExtension.class);
        this.modrinth = objects.newInstance(ModrinthExtension.class);
        this.curseforge = objects.newInstance(CurseForgeExtension.class);
        this.release = objects.newInstance(ReleaseExtension.class);

        this.license = objects.property(String.class);
        this.displayName = objects.property(String.class);
        this.description = objects.property(String.class);
        this.authors = objects.listProperty(String.class);
        this.repository = objects.property(String.class);
        this.homepage = objects.property(String.class);
        this.issues = objects.property(String.class);
        this.icon = objects.property(String.class);
        this.logoFile = objects.property(String.class);
        this.requiredSide = objects.property(String.class);
        this.archivesSuffix = objects.property(String.class);
        this.commonSourcesDir = objects.property(String.class);
        this.commonSourcesDir.convention("common");
        this.publishLoaderOrder = objects.listProperty(String.class);
        this.publishLoaderOrder.convention(java.util.List.of("forge", "neoforge", "fabric"));
    }

    /**
     * Flips this project into "this project IS the shared library" mode
     * Disables {@code populateModResources}, constants
     * generation, and the relocating shadow JAR. Mutually exclusive with
     * library <em>bundling</em>: a project that <em>is</em> the library
     * doesn't bundle itself.
     */
    public void libraryMode() {
        this.libraryMode = true;
    }

    public boolean isLibraryMode() {
        return libraryMode;
    }

    /**
     * Flips this project into "loader-neutral library" mode — a library
     * subproject that publishes a single loader-neutral JAR rather than
     * one JAR per Fabric / NeoForge / Forge axis. Used by Trove
     * Used for modules whose bytecode is identical across loaders
     * AND whose deps don't pin a loader axis.
     *
     * <p>The actual mode-switch happens in {@code AllayPlugin.apply()}
     * based on the {@code loader_neutral=true} property in this
     * subproject's {@code gradle.properties}: that's what tells
     * {@code apply()} to skip every per-loader configurator. The DSL
     * method exists for documentation symmetry with
     * {@link #libraryMode()} so build scripts can declare the
     * mode in one obvious place, but if {@code loader_neutral} is unset
     * (or {@code false}) this method is a no-op — apply() has already
     * committed to the per-loader code path by the time the build
     * script's {@code allay {…}} block runs.
     */
    public void loaderNeutralLibraryMode() {
        this.loaderNeutralLibraryMode = true;
    }

    public boolean isLoaderNeutralLibraryMode() {
        return loaderNeutralLibraryMode;
    }

    public ConstantsExtension getConstants() {
        return constants;
    }

    public AnnotationsExtension getAnnotations() {
        return annotations;
    }

    public DatagenExtension getDatagen() {
        return datagen;
    }

    public GameTestExtension getGametest() {
        return gametest;
    }

    public ModrinthExtension getModrinth() {
        return modrinth;
    }

    public CurseForgeExtension getCurseforge() {
        return curseforge;
    }

    public ReleaseExtension getRelease() {
        return release;
    }

    /**
     * SPDX license identifier for the mod. Written as {@code license}
     * on Fabric and as top-level {@code license} on NeoForge / Forge
     * (defaulting to {@code "All Rights Reserved"} there when unset), and
     * as the Maven POM's license name (left out when unset).
     */
    public Property<String> getLicense() {
        return license;
    }

    /**
     * Human-readable display name of the mod. Written as {@code name}
     * on Fabric, as {@code [[mods]].displayName} on NeoForge / Forge and
     * as the Maven POM's {@code name}. When unset, the loader manifest's
     * existing field is preserved verbatim, or defaults to the mod id, and
     * the POM has no name.
     */
    public Property<String> getDisplayName() {
        return displayName;
    }

    /**
     * Free-form description of the mod, written into the loader's manifest
     * as {@code description} on Fabric and {@code [[mods]].description} on
     * NeoForge / Forge, and into the Maven POM. Optional: when unset, the
     * loader manifest's existing description field (if any) is preserved
     * verbatim; an authored manifest description always wins over the DSL
     * value. The manifests get a {@code Built with Allay v{version}.}
     * footer regardless of which source the description came from; the
     * POM does not.
     */
    public Property<String> getDescription() {
        return description;
    }

    /**
     * Mod authors. Written as a JSON array of strings in
     * {@code fabric.mod.json}'s {@code authors} field; joined with
     * {@code ", "} into a single string in NeoForge / Forge's
     * {@code [[mods]].authors} (those schemas store authors as a single
     * string rather than an array). Optional: when unset, the loader
     * manifest's existing {@code authors} field is preserved verbatim.
     */
    public ListProperty<String> getAuthors() {
        return authors;
    }

    /**
     * Umbrella-only: the order (by loader id) in which the per-loader
     * {@code publishToModrinth} / {@code publishToCurseForge} uploads run
     * when a single root invocation publishes every loader. Default
     * {@code [forge, neoforge, fabric]}, so Fabric uploads last and shows up
     * as the newest version. Realised via {@code mustRunAfter} on the
     * per-loader publish tasks; loaders absent from the build are skipped.
     */
    public ListProperty<String> getPublishLoaderOrder() {
        return publishLoaderOrder;
    }

    /**
     * URL of the mod's source-code repository. Written as
     * {@code contact.sources} on Fabric and as {@code [[mods]].sourceURL}
     * on NeoForge / Forge. Distinct from a future {@code homepage} /
     * {@code displayURL} field (which would map to the user-facing
     * project page rather than the source tree). Optional: when unset,
     * the loader manifest's existing field is preserved verbatim.
     */
    public Property<String> getRepository() {
        return repository;
    }

    /**
     * URL of the mod's user-facing project page. Written as
     * {@code contact.homepage} on Fabric and as {@code [[mods]].displayURL}
     * on NeoForge / Forge. Optional: when unset, the loader manifest's
     * existing field is preserved verbatim.
     */
    public Property<String> getHomepage() {
        return homepage;
    }

    /**
     * URL of the mod's issue tracker. Written as {@code contact.issues}
     * on Fabric and as {@code issueTrackerURL} (top-level) on
     * NeoForge / Forge. Optional: when unset, the loader manifest's
     * existing field is preserved verbatim.
     */
    public Property<String> getIssues() {
        return issues;
    }

    /**
     * Path to the mod's icon image within the JAR. Written as
     * {@code icon} on Fabric and {@code [[mods]].iconFile} on NeoForge
     * (its 26.2+ mod list renders a per-row icon from that key; Forge's
     * mod list has no analog, so nothing is emitted there). Also the
     * fallback for {@code [[mods]].logoFile} on NeoForge / Forge when
     * {@link #getLogoFile() logoFile} is unset. Supports
     * {@code ${modId}} token expansion. Defaults to
     * {@code assets/${modId}/icon.png} when unset.
     */
    public Property<String> getIcon() {
        return icon;
    }

    /**
     * Path to the mod's logo image in the Forge / NeoForge mod list.
     * Written as {@code [[mods]].logoFile} on NeoForge / Forge only.
     * When unset, falls back to {@link #getIcon() icon}. Use this to
     * show a banner in the mod list while keeping a square icon for
     * Fabric.
     */
    public Property<String> getLogoFile() {
        return logoFile;
    }

    /**
     * Which side of a multiplayer connection needs the mod: {@code "both"}
     * (the default), {@code "server"} (players can join without it) or
     * {@code "client"} (it works on any server). Written as
     * {@code [[mods]].displayTest} on Forge, as {@code IGNORE_SERVER_VERSION}
     * or {@code IGNORE_ALL_VERSION}, so Forge's server list doesn't mark a
     * server incompatible because one side lacks the mod. NeoForge 26.1+ and
     * Fabric have no such check, so nothing is written there. An authored
     * {@code displayTest} wins.
     */
    public Property<String> getRequiredSide() {
        return requiredSide;
    }

    /**
     * Suffix appended to {@code mod_id} when deriving {@code archivesName}
     * and the Maven {@code artifactId}. Convention is the {@code loader}
     * property value for per-loader subprojects (set by
     * {@link me.roundaround.allay.config.CompilationConfigurator}); absent
     * for loader-neutral and umbrella projects. Override to use a custom
     * suffix or {@code .set("")} to suppress the suffix entirely.
     */
    public Property<String> getArchivesSuffix() {
        return archivesSuffix;
    }

    /**
     * Name of the shared source directory whose {@code src/main/java} and
     * {@code src/main/resources} subtrees are attached to every per-loader
     * subproject under an umbrella. Resolved relative to the umbrella's
     * project directory. Convention is {@code "common"}; set to {@code ""}
     * to disable auto-detection.
     *
     * <p>Declared on the umbrella's {@code allay { … }} block and inherited
     * by loader subprojects via {@link #inheritFrom}. Each subproject can
     * override if needed, but the typical usage is a single umbrella-level
     * declaration.
     */
    public Property<String> getCommonSourcesDir() {
        return commonSourcesDir;
    }

    public void constants(Action<? super ConstantsExtension> action) {
        action.execute(constants);
    }

    public void annotations(Action<? super AnnotationsExtension> action) {
        action.execute(annotations);
    }

    public void datagen(Action<? super DatagenExtension> action) {
        action.execute(datagen);
    }

    public void gametest(Action<? super GameTestExtension> action) {
        action.execute(gametest);
    }

    public void modrinth(Action<? super ModrinthExtension> action) {
        action.execute(modrinth);
    }

    public void curseforge(Action<? super CurseForgeExtension> action) {
        action.execute(curseforge);
    }

    public void release(Action<? super ReleaseExtension> action) {
        action.execute(release);
    }

    /**
     * Make this extension's managed Properties default
     * to {@code parent}'s via {@link org.gradle.api.provider.Property#convention} —
     * the umbrella project declares a single shared {@code allay { … }}
     * block, and each loader subproject's extension inherits those values
     * without re-declaration. Each subproject can still override any
     * field by calling {@code .set(...)} directly.
     *
     * <p>Managed-type sub-extensions ({@link AnnotationsExtension},
     * {@link ModrinthExtension}, {@link CurseForgeExtension},
     * {@link ReleaseExtension}) participate here, plus the three
     * top-level identity Properties ({@link #getDescription()},
     * {@link #getAuthors()}, {@link #getRepository()}).
     * {@link ConstantsExtension}'s {@code values} Map is still
     * non-managed and does NOT flow through this method — the umbrella's
     * user-values reach loader subprojects via a different
     * route (the umbrella's {@code generateConstants} writes a shared
     * {@code Constants.java} that each loader subproject's main source
     * set picks up via {@code srcDir(umbrellaGenerate)}), so DSL-level
     * inheritance of the Map would be a redundant second channel. The
     * managed {@code className} Property on {@code ConstantsExtension}
     * isn't inherited either — its defaults intentionally differ between
     * umbrella ({@code "Constants"}) and per-loader
     * ({@code "{LoaderPascalCase}Constants"}) so the two outputs never
     * collide in the shared {@code generated} package.
     *
     * <p>Allay retired the {@code library { … }} sub-block; library
     * bundling has no DSL or property surface. Consumers declare deps
     * on the {@code libBundle} configuration directly.
     *
     * <p>{@link #libraryMode()} also does not inherit: it's a
     * per-project "this project IS the library" flag, not a shared knob.
     */
    public void inheritFrom(AllayExtension parent) {
        annotations.inheritFrom(parent.getAnnotations());
        datagen.inheritFrom(parent.getDatagen());
        gametest.inheritFrom(parent.getGametest());
        modrinth.inheritFrom(parent.getModrinth());
        curseforge.inheritFrom(parent.getCurseforge());
        release.inheritFrom(parent.getRelease());

        license.convention(parent.getLicense());
        displayName.convention(parent.getDisplayName());
        description.convention(parent.getDescription());
        authors.convention(parent.getAuthors());
        repository.convention(parent.getRepository());
        homepage.convention(parent.getHomepage());
        issues.convention(parent.getIssues());
        icon.convention(parent.getIcon());
        logoFile.convention(parent.getLogoFile());
        requiredSide.convention(parent.getRequiredSide());
        archivesSuffix.convention(parent.getArchivesSuffix());
        commonSourcesDir.convention(parent.getCommonSourcesDir());
    }
}
