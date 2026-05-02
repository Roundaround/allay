package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import me.roundaround.allay.Constants;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.LibraryExtension;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.artifacts.dsl.RepositoryHandler;
import org.gradle.api.plugins.BasePluginExtension;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.compile.JavaCompile;

import java.util.List;

/**
 * Wires project group/version/archives-name, Java compile defaults, the
 * always-on dependencies, and (in {@code afterEvaluate}) repositories and
 * the conditional dependency set (SPEC §5.1, §5.2, §5.3).
 *
 * <p>The afterEvaluate split exists because {@link LibraryExtension#getLocal()}
 * is set from the {@code allay { library { ... } }} DSL block, which only
 * runs after the plugin has been applied. Repositories that need to know
 * "should Maven Local be consulted for the library?" therefore can't be
 * registered until evaluation finishes. SPEC §5.2 is explicit about this.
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

        project.afterEvaluate(p -> {
            AllayExtension extension = p.getExtensions().getByType(AllayExtension.class);
            addRepositories(p, extension);
            addConditionalDependencies(p);
        });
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

    private void addRepositories(Project project, AllayExtension extension) {
        RepositoryHandler repositories = project.getRepositories();

        repositories.maven(repo -> {
            repo.setName(Constants.Repositories.ROUNDAROUND_NAME);
            repo.setUrl(Constants.Repositories.ROUNDAROUND_URL);
        });

        // FabricMC's repo always added — fabric-loader is the entry-point launcher and is
        // required to actually run the consumer mod, regardless of whether fabric-api is in
        // use. Going beyond what SPEC §5.2 lists, but the spec lists fabric-loader as a
        // mandatory implementation dep (§5.3) which would otherwise be unresolvable.
        repositories.maven(repo -> {
            repo.setName(Constants.Repositories.FABRIC_NAME);
            repo.setUrl(Constants.Repositories.FABRIC_URL);
        });

        if (properties.modMenuVersion.isPresent()) {
            repositories.maven(repo -> {
                repo.setName(Constants.Repositories.MOD_MENU_NAME);
                repo.setUrl(Constants.Repositories.MOD_MENU_URL);
            });
        }

        addOptionalMavenLocal(project, extension);
    }

    /**
     * Add Maven Local with an exclusive content filter restricted to (a) the
     * library's modules when {@code library.local=true}, and (b) the plugin
     * itself + its marker when {@code allay_plugin_maven_local=true}. The
     * exclusivity is critical: an unrestricted Maven Local would shadow
     * every transitive dependency and break reproducibility (SPEC §5.2).
     */
    private void addOptionalMavenLocal(Project project, AllayExtension extension) {
        LibraryExtension library = extension.getLibrary();
        boolean useForLib = library.isActive() && library.getLocal().getOrElse(false);
        boolean useForPlugin = properties.allayPluginMavenLocal.get();

        if (!useForLib && !useForPlugin) {
            return;
        }

        // Library identity is parameterized — group can differ from Constants.GROUP if the
        // library's coordinates point elsewhere. resolvedArtifactIds folds in the perLoader
        // axis and the transitive module-dependency expansion.
        LibraryIdentity libIdentity = useForLib ? library.getIdentity() : null;
        List<String> libraryArtifactIds = useForLib
                ? library.resolvedArtifactIds(LoaderProfile.FABRIC.id())
                : List.of();

        project.getRepositories().exclusiveContent(def -> {
            def.forRepository(project.getRepositories()::mavenLocal);
            def.filter(content -> {
                if (libIdentity != null) {
                    for (String id : libraryArtifactIds) {
                        content.includeModule(libIdentity.group(), id);
                    }
                }
                if (useForPlugin) {
                    content.includeModule(Constants.GROUP, Constants.ARTIFACT);
                    content.includeGroup(Constants.PLUGIN_MARKER_GROUP);
                }
            });
        });
    }

    private void addConditionalDependencies(Project project) {
        DependencyHandler dependencies = project.getDependencies();

        // fabric-loader is always added — it's the launcher entry point and required by
        // anything that consumer mods actually do at runtime (SPEC §5.3).
        dependencies.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME,
                Constants.fabricLoaderCoordinates(properties.loaderVersion.get()));

        if (properties.initLoaderTesting.get()) {
            dependencies.add(JavaPlugin.TEST_IMPLEMENTATION_CONFIGURATION_NAME,
                    Constants.fabricLoaderJUnitCoordinates(properties.loaderVersion.get()));
        }

        if (properties.fabricVersion.isPresent()) {
            dependencies.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME,
                    Constants.fabricApiCoordinates(
                            properties.fabricVersion.get(),
                            properties.minecraftVersion.get()));
        }

        if (properties.modMenuVersion.isPresent()) {
            String configuration = properties.modMenuCompileOnly.get()
                    ? JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME
                    : JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME;
            dependencies.add(configuration,
                    Constants.modMenuCoordinates(properties.modMenuVersion.get()));
        }

        if (properties.devLoginVersion.isPresent()) {
            dependencies.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME,
                    Constants.devLoginCoordinates(properties.devLoginVersion.get()));
        }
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
