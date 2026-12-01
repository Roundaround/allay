package me.roundaround.allay.config;

import org.gradle.api.Project;

/**
 * Applies the stock Gradle plugins Allay layers on top of:
 * {@code java-library} and {@code maven-publish}. The shading plugin
 * ({@code com.gradleup.shadow}) is deferred to the library-bundling phase
 * — only the bundled-import surface is needed today and pulling in
 * the dependency before it's used would bloat consumer classpaths.
 */
public final class CorePluginsConfigurator implements Configurator {

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply("java-library");
        project.getPluginManager().apply("maven-publish");
    }
}
