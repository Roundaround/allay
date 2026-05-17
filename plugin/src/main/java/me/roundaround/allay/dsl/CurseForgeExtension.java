package me.roundaround.allay.dsl;

import org.gradle.api.Action;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Property;

import javax.inject.Inject;

/**
 * Declares the consumer mod's CurseForge project identity and dependency
 * relations (SPEC §4.7). Same shape as {@link ModrinthExtension}, but
 * project IDs and dependency identifiers are numeric — CurseForge's
 * public API does not accept slugs.
 *
 * <p>{@link #getProjectId()} is created via {@code objects.property(...)}
 * rather than declared as an abstract managed getter for the same reason
 * {@link ModrinthExtension} does: parametrized {@code @Inject} constructor
 * is incompatible with abstract managed Property getters.
 */
public abstract class CurseForgeExtension {

    private final Property<Integer> projectId;
    private final CurseForgeDependencies dependencies;

    @Inject
    public CurseForgeExtension(ObjectFactory objects) {
        this.projectId = objects.property(Integer.class);
        this.dependencies = objects.newInstance(CurseForgeDependencies.class);
    }

    public Property<Integer> getProjectId() {
        return projectId;
    }

    public CurseForgeDependencies getDependencies() {
        return dependencies;
    }

    public void dependencies(Action<? super CurseForgeDependencies> action) {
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
    public void inheritFrom(CurseForgeExtension parent) {
        projectId.convention(parent.getProjectId());
        dependencies.inheritFrom(parent.getDependencies());
    }
}
