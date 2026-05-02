package me.roundaround.allay.dsl;

import org.gradle.api.Action;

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
 * {@link SubFeature} directly via {@code getEntrypoints().isEnabled()}.
 */
public abstract class AnnotationsExtension {

    private boolean enabled = true;
    private final SubFeature entrypoints = new SubFeature();
    private final SubFeature mixins = new SubFeature();
    private final SubFeature injectedInterfaces = new SubFeature();

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled && anyChildLocallyEnabled();
    }

    public boolean isEntrypointsEnabled() {
        return enabled && entrypoints.enabled;
    }

    public boolean isMixinsEnabled() {
        return enabled && mixins.enabled;
    }

    public boolean isInjectedInterfacesEnabled() {
        return enabled && injectedInterfaces.enabled;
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

    private boolean anyChildLocallyEnabled() {
        return entrypoints.enabled || mixins.enabled || injectedInterfaces.enabled;
    }

    public static final class SubFeature {
        private boolean enabled = true;

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isEnabled() {
            return enabled;
        }
    }
}
