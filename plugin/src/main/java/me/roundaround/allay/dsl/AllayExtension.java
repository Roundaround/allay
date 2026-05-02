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
    private final VariantsExtension variants;
    private final AnnotationsExtension annotations;
    private final ModrinthExtension modrinth;
    private final CurseForgeExtension curseforge;
    private final ReleaseExtension release;

    private boolean configuredForLibrary = false;

    @Inject
    public AllayExtension(ObjectFactory objects) {
        this.library = objects.newInstance(LibraryExtension.class);
        this.constants = objects.newInstance(ConstantsExtension.class);
        this.variants = objects.newInstance(VariantsExtension.class);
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

    public VariantsExtension getVariants() {
        return variants;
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

    public void variants(Action<? super VariantsExtension> action) {
        action.execute(variants);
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
}
