package me.roundaround.allay.publish.description;

import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;

import java.util.Map;

/**
 * The {@code ${TOKEN}} bindings every workflow-3 task needs. Shared as an
 * interface so the offline renderer and the two upload tasks are wired from
 * one place despite not sharing a base class.
 */
public interface DescriptionTokens {

    @Input
    Property<String> getGroupId();

    @Input
    Property<String> getModId();

    @Input
    Property<String> getModName();

    @Input
    Property<String> getVersion();

    @Input
    Property<String> getMinecraftVersion();

    @Input
    Property<String> getFullVersion();

    /** Resolve these properties into the renderer's binding map. */
    default Map<String, String> bindings() {
        return DescriptionRenderer.buildBindings(
                getGroupId().get(),
                getModId().get(),
                getModName().get(),
                getVersion().get(),
                getMinecraftVersion().get(),
                getFullVersion().get());
    }
}
