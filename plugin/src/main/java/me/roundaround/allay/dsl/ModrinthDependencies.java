package me.roundaround.allay.dsl;

import org.gradle.api.model.ObjectFactory;

import javax.inject.Inject;

/**
 * Modrinth-flavoured {@link PlatformDependencies} — IDs are project slugs
 * ({@code "fabric-api"}) or numeric ID strings.
 */
public abstract class ModrinthDependencies extends PlatformDependencies<String> {

    @Inject
    public ModrinthDependencies(ObjectFactory objects) {
        super(objects, String.class);
    }
}
