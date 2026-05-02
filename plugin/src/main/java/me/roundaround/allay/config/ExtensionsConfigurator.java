package me.roundaround.allay.config;

import me.roundaround.allay.dsl.AllayExtension;
import org.gradle.api.Project;

/**
 * Registers the {@code allay { … }} DSL extension on the project (SPEC
 * §2.2 / §4). The extension itself constructs every sub-block via
 * {@link org.gradle.api.model.ObjectFactory ObjectFactory} so this
 * configurator stays I/O-free at configuration time.
 */
public final class ExtensionsConfigurator implements Configurator {

    @Override
    public void apply(Project project) {
        project.getExtensions().create("allay", AllayExtension.class);
    }
}
