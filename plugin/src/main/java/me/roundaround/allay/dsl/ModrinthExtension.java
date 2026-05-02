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
}
