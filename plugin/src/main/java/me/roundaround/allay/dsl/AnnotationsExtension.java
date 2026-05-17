package me.roundaround.allay.dsl;

import org.gradle.api.Action;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Property;

import javax.inject.Inject;

/**
 * Toggles for the annotation-driven auto-registration features
 * (SPEC §4.4). All three sub-features and the parent flag default to
 * enabled.
 *
 * <p>Propagation rules from the spec:
 * <ul>
 *   <li><b>Parent → children:</b> disabling the parent disables every
 *       child's effective state regardless of the child's own flag.</li>
 *   <li><b>All children → parent:</b> when every child is disabled, the
 *       parent's effective state also becomes false even if its own flag
 *       is still true. The user's mental model is "if nothing's left to
 *       process, the feature isn't really on."</li>
 * </ul>
 *
 * <p>The {@code isXEnabled()} accessors return the effective state.
 * Callers that need the raw user flag can reach the inner
 * {@link SubFeature} directly via {@code getEntrypoints().getEnabled().get()}.
 *
 * <p>{@link #getEnabled()} is created via {@code objects.property(...)}
 * rather than declared as an abstract managed getter because the
 * {@code @Inject} constructor takes {@link ObjectFactory} (used to
 * instantiate the three SubFeatures) — Gradle's class generator does
 * not auto-implement abstract {@code Property<T>} getters on a class
 * that also carries a parametrized {@code @Inject} constructor.
 * {@link SubFeature} has a no-arg constructor, so it uses the standard
 * managed-Property pattern.
 */
public abstract class AnnotationsExtension {

    private final Property<Boolean> enabled;
    private final SubFeature entrypoints;
    private final SubFeature mixins;
    private final SubFeature injectedInterfaces;

    @Inject
    public AnnotationsExtension(ObjectFactory objects) {
        this.enabled = objects.property(Boolean.class).convention(true);
        this.entrypoints = objects.newInstance(SubFeature.class);
        this.mixins = objects.newInstance(SubFeature.class);
        this.injectedInterfaces = objects.newInstance(SubFeature.class);
    }

    public Property<Boolean> getEnabled() {
        return enabled;
    }

    public boolean isEnabled() {
        return enabled.get() && anyChildLocallyEnabled();
    }

    public boolean isEntrypointsEnabled() {
        return enabled.get() && entrypoints.getEnabled().get();
    }

    public boolean isMixinsEnabled() {
        return enabled.get() && mixins.getEnabled().get();
    }

    public boolean isInjectedInterfacesEnabled() {
        return enabled.get() && injectedInterfaces.getEnabled().get();
    }

    public SubFeature getEntrypoints() {
        return entrypoints;
    }

    public SubFeature getMixins() {
        return mixins;
    }

    public SubFeature getInjectedInterfaces() {
        return injectedInterfaces;
    }

    public void entrypoints(Action<? super SubFeature> action) {
        action.execute(entrypoints);
    }

    public void mixins(Action<? super SubFeature> action) {
        action.execute(mixins);
    }

    public void injectedInterfaces(Action<? super SubFeature> action) {
        action.execute(injectedInterfaces);
    }

    /**
     * AL-036 DSL hoist. Wires this extension's managed Properties — both
     * the parent {@code enabled} flag and each {@link SubFeature}'s
     * {@code enabled} flag — to default to {@code parent}'s values via
     * {@link Property#convention}. The two propagation rules from §4.4
     * (parent disabled → all children effectively false; all children
     * disabled → parent effectively false) continue to hold against the
     * inherited convention values: {@link #isEnabled()} and its
     * per-child siblings read the effective Property value, so a
     * subproject that doesn't override anything sees the umbrella's
     * post-propagation behavior naturally.
     */
    public void inheritFrom(AnnotationsExtension parent) {
        enabled.convention(parent.getEnabled());
        entrypoints.inheritFrom(parent.getEntrypoints());
        mixins.inheritFrom(parent.getMixins());
        injectedInterfaces.inheritFrom(parent.getInjectedInterfaces());
    }

    private boolean anyChildLocallyEnabled() {
        return entrypoints.getEnabled().get()
                || mixins.getEnabled().get()
                || injectedInterfaces.getEnabled().get();
    }

    public abstract static class SubFeature {

        @Inject
        public SubFeature() {
            getEnabled().convention(true);
        }

        public abstract Property<Boolean> getEnabled();

        /**
         * AL-036 DSL hoist. Replaces this SubFeature's own
         * {@code convention(true)} — when the parent hasn't been
         * overridden either, parent's own {@code convention(true)}
         * is what gets propagated, so the documented default still
         * holds.
         */
        public void inheritFrom(SubFeature parent) {
            getEnabled().convention(parent.getEnabled());
        }
    }
}
