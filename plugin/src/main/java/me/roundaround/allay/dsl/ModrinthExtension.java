package me.roundaround.allay.dsl;

import org.gradle.api.Action;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Property;

import javax.inject.Inject;

/**
 * Declares the consumer mod's Modrinth project identity and dependency
 * relations (SPEC §4.6). When {@link #getProjectId()} is set, the Modrinth
 * workflows are eligible for this project; otherwise they're silently
 * skipped.
 *
 * <p>The {@code projectId} accepts either a Modrinth slug
 * ({@code "fabric-api"}) or a numeric ID string — the upload code (Phase
 * 15) uses whichever the user provided, since Modrinth's API accepts both.
 *
 * <p>{@link #getProjectId()} is created via {@code objects.property(...)}
 * rather than declared as an abstract managed getter because the
 * {@code @Inject} constructor takes {@link ObjectFactory} (used to
 * instantiate the managed {@link ModrinthDependencies}) — Gradle's class
 * generator does not auto-implement abstract {@code Property<T>} getters
 * on a class that also carries a parametrized {@code @Inject} constructor.
 */
public abstract class ModrinthExtension {

    private final Property<String> projectId;
    private final ModrinthDependencies dependencies;

    @Inject
    public ModrinthExtension(ObjectFactory objects) {
        this.projectId = objects.property(String.class);
        this.dependencies = objects.newInstance(ModrinthDependencies.class);
    }

    public Property<String> getProjectId() {
        return projectId;
    }

    public ModrinthDependencies getDependencies() {
        return dependencies;
    }

    public void dependencies(Action<? super ModrinthDependencies> action) {
        action.execute(dependencies);
    }

    /**
     * AL-001 DSL hoist + AL-036 follow-on. Wires this extension's managed
     * {@code projectId} Property and each of the four dependency-set
     * Properties to default to {@code parent}'s values via
     * {@link Property#convention}. The dependency-set conventions are
     * additive — a subproject's {@code required(id)} appends to the
     * inherited set rather than replacing it (see
     * {@link PlatformDependencies#inheritFrom}).
     */
    public void inheritFrom(ModrinthExtension parent) {
        projectId.convention(parent.getProjectId());
        dependencies.inheritFrom(parent.getDependencies());
    }
}
