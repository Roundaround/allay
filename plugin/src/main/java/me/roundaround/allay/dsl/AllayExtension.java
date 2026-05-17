package me.roundaround.allay.dsl;

import org.gradle.api.Action;
import org.gradle.api.model.ObjectFactory;

import javax.inject.Inject;

/**
 * Top-level {@code allay { … }} DSL block (SPEC §4). Aggregates every
 * sub-extension and exposes the {@link #configureForLibrary()} flag.
 *
 * <p>Sub-extensions are constructed via {@link ObjectFactory#newInstance}
 * so each one participates in Gradle's managed-type machinery (Property
 * injection, configuration-cache serialization, etc.).
 */
public abstract class AllayExtension {

    private final LibraryExtension library;
    private final ConstantsExtension constants;
    private final AnnotationsExtension annotations;
    private final ModrinthExtension modrinth;
    private final CurseForgeExtension curseforge;
    private final ReleaseExtension release;

    private boolean configuredForLibrary = false;

    @Inject
    public AllayExtension(ObjectFactory objects) {
        this.library = objects.newInstance(LibraryExtension.class);
        this.constants = objects.newInstance(ConstantsExtension.class);
        this.annotations = objects.newInstance(AnnotationsExtension.class);
        this.modrinth = objects.newInstance(ModrinthExtension.class);
        this.curseforge = objects.newInstance(CurseForgeExtension.class);
        this.release = objects.newInstance(ReleaseExtension.class);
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

    public LibraryExtension getLibrary() {
        return library;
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

    public void library(Action<? super LibraryExtension> action) {
        action.execute(library);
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
     * <p>Managed-type sub-extensions ({@link LibraryExtension},
     * {@link AnnotationsExtension}, {@link ModrinthExtension},
     * {@link CurseForgeExtension}, {@link ReleaseExtension}) participate
     * here. {@link ConstantsExtension}'s {@code values} Map is still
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
     * <p>{@link #configureForLibrary()} also does not inherit: it's a
     * per-project "this project IS the library" flag, not a shared knob.
     */
    public void inheritFrom(AllayExtension parent) {
        library.inheritFrom(parent.getLibrary());
        annotations.inheritFrom(parent.getAnnotations());
        modrinth.inheritFrom(parent.getModrinth());
        curseforge.inheritFrom(parent.getCurseforge());
        release.inheritFrom(parent.getRelease());
    }
}
