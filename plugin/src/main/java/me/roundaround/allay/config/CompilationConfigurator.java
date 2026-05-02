package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import me.roundaround.allay.Constants;
import org.gradle.api.Project;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.plugins.BasePluginExtension;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.compile.JavaCompile;

/**
 * Wires project group/version/archives-name, Java compile defaults, and the
 * dependencies that are always present on every Allay-applied project
 * (SPEC §5.1, §5.3).
 *
 * <p>Repositories and conditional dependencies (Fabric API, ModMenu,
 * DevLogin, the JUnit harness) are applied separately because they're
 * gated on optional properties or DSL state that's only settled after
 * project evaluation. See SPEC §5.2 — repositories are added in
 * {@code afterEvaluate}.
 */
public final class CompilationConfigurator implements Configurator {

    private final AllayProperties properties;

    public CompilationConfigurator(AllayProperties properties) {
        this.properties = properties;
    }

    @Override
    public void apply(Project project) {
        configureProjectIdentity(project);
        configureJava(project);
        addBaseDependencies(project);
    }

    private void configureProjectIdentity(Project project) {
        project.setGroup(properties.groupId.get());
        project.setVersion(properties.fullVersion().get());
        project.getExtensions()
                .getByType(BasePluginExtension.class)
                .getArchivesName()
                .set(properties.modId.get());
    }

    private void configureJava(Project project) {
        JavaPluginExtension java = project.getExtensions().getByType(JavaPluginExtension.class);
        java.withSourcesJar();

        // configureEach (lazy) instead of forEach (eager) so JavaCompile tasks
        // registered after this configurator runs are still covered, and so the
        // configuration block participates correctly in the configuration cache.
        project.getTasks().withType(JavaCompile.class).configureEach(task -> {
            task.getOptions().setEncoding("UTF-8");
            task.getOptions().getRelease().set(properties.javaVersion);
        });
    }

    private void addBaseDependencies(Project project) {
        DependencyHandler dependencies = project.getDependencies();

        String jetbrains = Constants.jetbrainsAnnotationsCoordinates(
                properties.jetbrainsAnnotations.getOrElse(Constants.DEFAULT_JETBRAINS_ANNOTATIONS));
        dependencies.add(JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME, jetbrains);
        dependencies.add(JavaPlugin.TEST_COMPILE_ONLY_CONFIGURATION_NAME, jetbrains);

        String pluginApi = Constants.pluginApiCoordinates(resolvePluginApiVersion());
        dependencies.add(JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME, pluginApi);
        dependencies.add(JavaPlugin.TEST_COMPILE_ONLY_CONFIGURATION_NAME, pluginApi);
    }

    /**
     * Pick the version of Allay's own api-jar the consumer compiles against.
     * SPEC §3.2: when {@code allay_plugin_maven_local} is false AND
     * {@code allay_plugin_snapshot} is true, the consumer wants the snapshot
     * channel; otherwise the consumer is using the exact published version
     * the plugin currently is (Maven Local serves it at that exact version).
     */
    private String resolvePluginApiVersion() {
        boolean useMavenLocal = properties.allayPluginMavenLocal.get();
        boolean useSnapshot = properties.allayPluginSnapshot.get();
        String version = AllayVersion.read();
        if (!useMavenLocal && useSnapshot) {
            return Constants.snapshotOf(version);
        }
        return version;
    }
}
