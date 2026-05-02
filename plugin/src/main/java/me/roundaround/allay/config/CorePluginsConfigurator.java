package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import org.gradle.api.Project;

/**
 * Applies the stock Gradle plugins Allay layers on top of (SPEC §2.1):
 * {@code java-library} unconditionally, {@code maven-publish} only when
 * Maven credentials are configured. The shading plugin
 * ({@code com.gradleup.shadow}) is deferred to the library-bundling phase
 * because Phase 2 doesn't yet ship any shading code paths and pulling in
 * the dependency before it's used would bloat consumer classpaths.
 */
public final class CorePluginsConfigurator implements Configurator {

    private final AllayProperties properties;

    public CorePluginsConfigurator(AllayProperties properties) {
        this.properties = properties;
    }

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply("java-library");

        if (properties.hasMavenCredentials()) {
            project.getPluginManager().apply("maven-publish");
        }
    }
}
