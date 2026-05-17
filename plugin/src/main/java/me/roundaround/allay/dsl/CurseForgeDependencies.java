package me.roundaround.allay.dsl;

import org.gradle.api.model.ObjectFactory;

import javax.inject.Inject;

/**
 * CurseForge-flavoured {@link PlatformDependencies} — IDs are numeric
 * project IDs (CurseForge does not accept slugs in the public API).
 */
public abstract class CurseForgeDependencies extends PlatformDependencies<Integer> {

    @Inject
    public CurseForgeDependencies(ObjectFactory objects) {
        super(objects, Integer.class);
    }
}
