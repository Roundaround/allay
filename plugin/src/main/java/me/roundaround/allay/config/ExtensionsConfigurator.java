package me.roundaround.allay.config;

import me.roundaround.allay.dsl.AllayExtension;
import org.gradle.api.Project;

/**
 * Registers the {@code allay { … }} DSL extension on the project (SPEC
 * §2.2 / §4). The extension itself constructs every sub-block via
 * {@link org.gradle.api.model.ObjectFactory ObjectFactory} so this
 * configurator stays I/O-free at configuration time.
 *
 * <p>AL-001 DSL hoist: when this configurator runs against a subproject
 * whose parent project also has an {@code AllayExtension} registered
 * (the umbrella-project pattern), the new extension is wired to inherit
 * every managed Property's value from the parent's extension. The
 * umbrella's {@code allay { … }} block becomes the shared default; each
 * loader subproject's block carries only the loader-specific overrides
 * (or no block at all).
 *
 * <p>{@link me.roundaround.allay.AllayPlugin} invokes this configurator
 * unconditionally — BEFORE the {@code allay_disabled=true} short-circuit
 * AND before any per-project validation — so that an umbrella project
 * with no loader of its own can still declare a populated
 * {@code allay { … }} block for its children.
 */
public final class ExtensionsConfigurator implements Configurator {

    @Override
    public void apply(Project project) {
        AllayExtension child = project.getExtensions().create("allay", AllayExtension.class);

        // Convention inheritance is wired AT APPLY TIME, not in afterEvaluate:
        // Property.convention(Provider) captures the parent's Provider lazily,
        // so the actual value lookup happens at access time. Even if the
        // umbrella's `allay { … }` block hasn't run yet when this fires (it
        // typically has, since Gradle evaluates the root before subprojects
        // in default ordering), the resolved value reflects whatever the
        // parent extension carries at the moment the child's Property is
        // queried.
        Project parent = project.getParent();
        if (parent == null) {
            return;
        }
        AllayExtension parentExt = parent.getExtensions().findByType(AllayExtension.class);
        if (parentExt == null) {
            // Parent is a regular Gradle project that doesn't apply Allay —
            // not an umbrella, no inheritance to wire. (Single-loader
            // consumers under a non-Allay parent take this path too.)
            return;
        }
        child.inheritFrom(parentExt);
    }
}
