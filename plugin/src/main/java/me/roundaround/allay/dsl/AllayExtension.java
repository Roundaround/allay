package me.roundaround.allay.dsl;

import org.gradle.api.Action;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;

import javax.inject.Inject;

/**
 * Top-level {@code allay { … }} DSL block (SPEC §4). Aggregates every
 * sub-extension, exposes the {@link #configureForLibrary()} flag, and
 * carries three identity-level mod-metadata properties
 * ({@link #getDescription() description}, {@link #getAuthors() authors},
 * {@link #getRepository() repository}) that the per-loader
 * {@link me.roundaround.allay.resources.ManifestPatcher} writes into the
 * loader's manifest (SPEC §5.5 step 2). Hoisting these to the umbrella
 * eliminates the per-loader copy of identical strings that every
 * multi-loader consumer used to hand-author across
 * {@code fabric.mod.json} / {@code neoforge.mods.toml} / {@code mods.toml}.
 *
 * <p>AL-002 retired the {@code library { … }} sub-block in favor of the
 * {@code library_id} / {@code library_version} / {@code library_per_loader}
 * project properties (SPEC §3.2). The activation predicate now lives on
 * {@link me.roundaround.allay.AllayProperties#hasLibraryBundle()} and the
 * bundle configuration is the literal {@code libBundle} (was
 * {@code {libId}Bundle}). The DSL block went away because both knobs were
 * naturally expressible alongside {@code library_id} — which already had to
 * be a property to exist at plugin-apply (before the build script's
 * {@code dependencies { … }} block runs) — and the library sub-block was the
 * last place {@code AllayExtension} aggregated a state field that
 * configurators read at task time.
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
    private final ModrinthExtension modrinth;
    private final CurseForgeExtension curseforge;
    private final ReleaseExtension release;

    private final Property<String> description;
    private final ListProperty<String> authors;
    private final Property<String> repository;

    private boolean configuredForLibrary = false;

    @Inject
    public AllayExtension(ObjectFactory objects) {
        this.constants = objects.newInstance(ConstantsExtension.class);
        this.annotations = objects.newInstance(AnnotationsExtension.class);
        this.modrinth = objects.newInstance(ModrinthExtension.class);
        this.curseforge = objects.newInstance(CurseForgeExtension.class);
        this.release = objects.newInstance(ReleaseExtension.class);

        this.description = objects.property(String.class);
        this.authors = objects.listProperty(String.class);
        this.repository = objects.property(String.class);
    }

    /**
     * Flips this project into "this project IS the shared library" mode
     * (SPEC §4.5 / §5.4). Disables {@code populateModResources}, constants
     * generation, and the relocating shadow JAR. Mutually exclusive with
     * library <em>bundling</em>: a project that <em>is</em> the library
     * doesn't bundle itself.
     */
    public void configureForLibrary() {
        this.configuredForLibrary = true;
    }

    public boolean isConfiguredForLibrary() {
        return configuredForLibrary;
    }

    public ConstantsExtension getConstants() {
        return constants;
    }

    public AnnotationsExtension getAnnotations() {
        return annotations;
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
     * Free-form description of the mod, written into the loader's manifest
     * as {@code description} on Fabric and {@code [[mods]].description} on
     * NeoForge / Forge. Optional: when unset, the loader manifest's
     * existing description field (if any) is preserved verbatim; an
     * authored manifest description always wins over the DSL value
     * (matches the "consumer's choices win" tie-breaking the patchers use
     * for every other field). The {@code Built with Allay v{version}.}
     * footer is appended regardless of which source the description came
     * from.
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

    public void constants(Action<? super ConstantsExtension> action) {
        action.execute(constants);
    }

    public void annotations(Action<? super AnnotationsExtension> action) {
        action.execute(annotations);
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
     * AL-001 DSL hoist. Make this extension's managed Properties default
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
     * non-managed and does NOT flow through this method — under AL-035
     * the umbrella's user-values reach loader subprojects via a different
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
     * <p>AL-002 retired the {@code library { … }} sub-block; library
     * bundling configuration now lives entirely in
     * {@code gradle.properties} ({@code library_id},
     * {@code library_version}, {@code library_per_loader}), which the
     * existing root → subproject {@code AllayProperties} resolution path
     * already hoists for multi-loader umbrellas (no DSL-level inheritance
     * needed).
     *
     * <p>{@link #configureForLibrary()} also does not inherit: it's a
     * per-project "this project IS the library" flag, not a shared knob.
     */
    public void inheritFrom(AllayExtension parent) {
        annotations.inheritFrom(parent.getAnnotations());
        modrinth.inheritFrom(parent.getModrinth());
        curseforge.inheritFrom(parent.getCurseforge());
        release.inheritFrom(parent.getRelease());

        description.convention(parent.getDescription());
        authors.convention(parent.getAuthors());
        repository.convention(parent.getRepository());
    }
}
