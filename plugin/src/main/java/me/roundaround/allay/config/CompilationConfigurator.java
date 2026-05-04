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
    private final LoaderProfile activeLoader;

    public CompilationConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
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

        // The active loader's official Maven (FabricMC for fabric, NeoForged for neoforge,
        // MinecraftForge for forge, QuiltMC for quilt) — required to resolve the launcher
        // dep (SPEC §5.2 + §5.3).
        repositories.maven(repo -> {
            repo.setName(activeLoader.repoName());
            repo.setUrl(activeLoader.repoUrl());
        });

        // ModMenu only exists on the Fabric-compatible side of the ecosystem.
        if (properties.modMenuVersion.isPresent() && activeLoader.fabricCompatibleAddons()) {
            repositories.maven(repo -> {
                repo.setName(Constants.Repositories.MOD_MENU_NAME);
                repo.setUrl(Constants.Repositories.MOD_MENU_URL);
            });
        }

        addFilteredMavenCentral(project);
        addOptionalMavenLocal(project, extension);
    }

    /**
     * Add Maven Central with an exclusive-content filter restricted to the
     * groups Allay itself depends on from Central — currently only
     * {@code org.jetbrains} (for the JetBrains annotations Allay adds to
     * {@code compileOnly}/{@code testCompileOnly}). The exclusivity
     * preserves SPEC §5.2's reproducibility-via-controlled-mirrors stance:
     * a consumer can't accidentally pull a random Central artifact via
     * Allay's registration; only the artifacts Allay itself adds are
     * resolvable through this repo.
     *
     * <p>If Allay later adds another base dependency from a Central-only
     * group (e.g. a different annotations library), extend the filter
     * here to whitelist it.
     */
    private static void addFilteredMavenCentral(Project project) {
        project.getRepositories().exclusiveContent(def -> {
            def.forRepository(project.getRepositories()::mavenCentral);
            def.filter(content -> content.includeGroup("org.jetbrains"));
        });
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
        // axis (the active loader id) and the transitive module-dependency expansion.
        LibraryIdentity libIdentity = useForLib ? library.getIdentity() : null;
        List<String> libraryArtifactIds = useForLib
                ? library.resolvedArtifactIds(activeLoader.id())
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

        // The active loader's launcher artifact is always added — it's the entry point
        // every consumer mod runs through (SPEC §5.3). Coordinate varies per loader:
        // net.fabricmc:fabric-loader, net.neoforged:neoforge, net.minecraftforge:forge,
        // org.quiltmc:quilt-loader.
        dependencies.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME,
                activeLoader.launcherCoordinate(properties.loaderVersion.get()));

        // Per-loader JUnit testing harness when init_loader_testing=true.
        // Fabric: net.fabricmc:fabric-loader-junit. NeoForge: net.neoforged:testframework.
        // Forge: net.minecraftforge:testframework. Quilt: piggybacks on the Fabric harness
        // because Quilt loader is binary-compatible with Fabric.
        if (properties.initLoaderTesting.get()) {
            String coord = switch (activeLoader) {
                case FABRIC -> Constants.fabricLoaderJUnitCoordinates(properties.loaderVersion.get());
                case NEOFORGE -> Constants.neoforgeTestFrameworkCoordinates(properties.loaderVersion.get());
                case FORGE -> Constants.forgeTestFrameworkCoordinates(properties.loaderVersion.get());
                case QUILT -> Constants.quiltLoaderJUnitCoordinates(properties.loaderVersion.get());
            };
            dependencies.add(JavaPlugin.TEST_IMPLEMENTATION_CONFIGURATION_NAME, coord);
        }

        // Fabric API — Fabric/Quilt only (Quilt is Fabric-API-compatible). NeoForge/Forge
        // bundle their API into the loader artifact itself, so there's no analog.
        if (properties.fabricVersion.isPresent() && activeLoader.fabricCompatibleAddons()) {
            dependencies.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME,
                    Constants.fabricApiCoordinates(
                            properties.fabricVersion.get(),
                            properties.minecraftVersion.get()));
        }

        // ModMenu — Fabric/Quilt only.
        if (properties.modMenuVersion.isPresent() && activeLoader.fabricCompatibleAddons()) {
            String configuration = properties.modMenuCompileOnly.get()
                    ? JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME
                    : JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME;
            dependencies.add(configuration,
                    Constants.modMenuCoordinates(properties.modMenuVersion.get()));
        }

        // DevLogin — Fabric/Quilt only.
        if (properties.devLoginVersion.isPresent() && activeLoader.fabricCompatibleAddons()) {
            dependencies.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME,
                    Constants.devLoginCoordinates(properties.devLoginVersion.get()));
        }

        // QSL is a Quilt-only optional add-on. Stretch goal — the artifact coordinate
        // is a placeholder until verified against a real Quilt consumer.
        if (properties.qslVersion.isPresent() && activeLoader == LoaderProfile.QUILT) {
            dependencies.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME,
                    "org.quiltmc:qsl:" + properties.qslVersion.get());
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
