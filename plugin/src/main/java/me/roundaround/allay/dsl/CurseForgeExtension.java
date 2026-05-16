package me.roundaround.allay.dsl;

import org.gradle.api.Action;
import org.gradle.api.provider.Property;

/**
 * Declares the consumer mod's CurseForge project identity and dependency
 * relations (SPEC §4.7). Same shape as {@link ModrinthExtension}, but
 * project IDs and dependency identifiers are numeric — CurseForge's
 * public API does not accept slugs.
 */
public abstract class CurseForgeExtension {

    private final CurseForgeDependencies dependencies = new CurseForgeDependencies();

    public abstract Property<Integer> getProjectId();

    public CurseForgeDependencies getDependencies() {
        return dependencies;
    }

    public void dependencies(Action<? super CurseForgeDependencies> action) {
        action.execute(dependencies);
    }

    /**
     * AL-001 DSL hoist. Wires this extension's managed Properties to
     * default to {@code parent}'s values via {@link Property#convention}.
     * Mirrors {@link ModrinthExtension#inheritFrom}; the non-managed
     * {@link CurseForgeDependencies} sub-block is not propagated.
     */
    public void inheritFrom(CurseForgeExtension parent) {
        getProjectId().convention(parent.getProjectId());
    }
}
