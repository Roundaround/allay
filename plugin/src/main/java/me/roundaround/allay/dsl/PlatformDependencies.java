package me.roundaround.allay.dsl;

import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.SetProperty;

import java.util.Collections;

/**
 * Shared {@code dependencies { … }} sub-block for every mod-hosting
 * platform (SPEC §4.6 / §4.7). Modrinth uses String IDs/slugs;
 * CurseForge uses numeric project IDs. The four declared relationships
 * are identical across platforms — only the ID type differs — so the
 * collection plumbing lives here and the subclass just fixes {@code T}.
 *
 * <p>Each relationship is backed by a Gradle {@link SetProperty} so the
 * umbrella's {@code dependencies { … }} contributions inherit into every
 * loader subproject's extension <em>additively</em>: a subproject's
 * {@code required(id)} call appends to the inherited convention rather
 * than replacing it (SPEC §4.0 dependency-set inheritance — the AL-036
 * follow-on). Insertion order is preserved (Gradle's {@code SetProperty}
 * is backed by {@code LinkedHashSet}) so generated upload payloads are
 * deterministic.
 */
public abstract class PlatformDependencies<T> {

    private final SetProperty<T> required;
    private final SetProperty<T> optional;
    private final SetProperty<T> incompatible;
    private final SetProperty<T> embedded;

    protected PlatformDependencies(ObjectFactory objects, Class<T> elementType) {
        this.required = objects.setProperty(elementType).convention(Collections.emptySet());
        this.optional = objects.setProperty(elementType).convention(Collections.emptySet());
        this.incompatible = objects.setProperty(elementType).convention(Collections.emptySet());
        this.embedded = objects.setProperty(elementType).convention(Collections.emptySet());
    }

    public void required(T id) {
        required.add(id);
    }

    public void optional(T id) {
        optional.add(id);
    }

    public void incompatible(T id) {
        incompatible.add(id);
    }

    public void embedded(T id) {
        embedded.add(id);
    }

    public SetProperty<T> getRequired() {
        return required;
    }

    public SetProperty<T> getOptional() {
        return optional;
    }

    public SetProperty<T> getIncompatible() {
        return incompatible;
    }

    public SetProperty<T> getEmbedded() {
        return embedded;
    }

    /**
     * AL-036 follow-on. Folds the parent's four dependency sets into
     * this one via {@link SetProperty#addAll(org.gradle.api.provider.Provider)}.
     * The {@code addAll} call captures the parent's {@code Provider}
     * lazily, so the umbrella's
     * {@code modrinth.dependencies { required("fabric-api") }} and a
     * loader subproject's {@code dependencies { required("modmenu") }}
     * merge to {@code [fabric-api, modmenu]} at resolution time.
     *
     * <p>Why {@code addAll} rather than {@link SetProperty#convention}:
     * Gradle's {@code SetProperty}/{@code ListProperty} treat
     * {@code add(...)} as an explicit-mode operation that discards the
     * convention — so {@code convention(parent)} followed by a
     * subproject's {@code required("modmenu")} would resolve to
     * {@code [modmenu]}, losing the umbrella's contribution. Using
     * {@code addAll(parent.getRequired())} captures the parent's set
     * as an additive entry in the property's collector chain, which
     * Gradle merges with any subsequent {@code add(...)} calls in
     * declaration order. Callers should invoke {@code inheritFrom}
     * before the consumer's build script runs, which Allay does in
     * its parent-extension wiring path so the umbrella's contribution
     * lands first in the merged order.
     *
     * <p>A consumer who wants to <em>fully replace</em> the inherited
     * set (rather than augment it) can call
     * {@code child.getDependencies().getRequired().set(...)} explicitly
     * — Gradle's standard "explicit value wins" semantics apply.
     */
    public void inheritFrom(PlatformDependencies<T> parent) {
        required.addAll(parent.getRequired());
        optional.addAll(parent.getOptional());
        incompatible.addAll(parent.getIncompatible());
        embedded.addAll(parent.getEmbedded());
    }
}
