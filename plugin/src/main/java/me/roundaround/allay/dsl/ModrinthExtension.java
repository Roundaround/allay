package me.roundaround.allay.dsl;

import org.gradle.api.Action;
import org.gradle.api.provider.Property;

/**
 * Declares the consumer mod's Modrinth project identity and dependency
 * relations (SPEC §4.6). When {@link #getProjectId()} is set, the Modrinth
 * workflows are eligible for this project; otherwise they're silently
 * skipped.
 *
 * <p>The {@code projectId} accepts either a Modrinth slug
 * ({@code "fabric-api"}) or a numeric ID string — the upload code (Phase
 * 15) uses whichever the user provided, since Modrinth's API accepts both.
 */
public abstract class ModrinthExtension {

    private final ModrinthDependencies dependencies = new ModrinthDependencies();

    public abstract Property<String> getProjectId();

    public ModrinthDependencies getDependencies() {
        return dependencies;
    }

    public void dependencies(Action<? super ModrinthDependencies> action) {
        action.execute(dependencies);
    }

    /**
     * AL-001 DSL hoist. Wires this extension's managed Properties to
     * default to {@code parent}'s values via {@link Property#convention}.
     * The {@link ModrinthDependencies} sub-block is non-managed plain
     * state and does not participate in convention inheritance — each
     * subproject still declares its own required/optional/incompatible/
     * embedded list. (Inheritance for those collections is the next
     * phase of AL-001.)
     */
    public void inheritFrom(ModrinthExtension parent) {
        getProjectId().convention(parent.getProjectId());
    }
}
