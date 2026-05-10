package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import me.roundaround.allay.Constants;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.LibraryExtension;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.properties.FabricInstallerLibrariesValueSource;
import me.roundaround.allay.properties.LoaderUserdevLibrariesValueSource;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.artifacts.dsl.RepositoryHandler;
import org.gradle.api.plugins.BasePluginExtension;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Provider;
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

        // Mojang's library Maven — required for com.mojang:* artifacts that
        // aren't on Central (logging, authlib, datafixerupper, brigadier, …).
        // NeoForge / Forge launcher transitives reach for these via normal
        // POM resolution, so without this repo `compileClasspath` for those
        // loaders fails to resolve. Fabric doesn't need it (Mojang classes
        // come in via GameArtifactConfigurator's out-of-band download path)
        // but registering unconditionally keeps the repo set loader-agnostic
        // and the includeGroup filter prevents shadowing of anything else.
        repositories.maven(repo -> {
            repo.setName(Constants.Repositories.MOJANG_LIBRARIES_NAME);
            repo.setUrl(Constants.Repositories.MOJANG_LIBRARIES_URL);
            repo.content(content -> content.includeGroup("com.mojang"));
        });

        // ModMenu only exists on the Fabric-compatible side of the ecosystem.
        if (properties.modMenuVersion.isPresent() && activeLoader.fabricCompatibleAddons()) {
            repositories.maven(repo -> {
                repo.setName(Constants.Repositories.MOD_MENU_NAME);
                repo.setUrl(Constants.Repositories.MOD_MENU_URL);
            });
        }

        addMavenCentral(project);
        addOptionalMavenLocal(project, extension);
    }

    /**
     * Add Maven Central as a project repository.
     *
     * <p>Originally registered with an {@code exclusiveContent} filter
     * restricted to {@code org.jetbrains} (for the JetBrains annotations
     * Allay adds to {@code compileOnly}/{@code testCompileOnly}) — the
     * intent was to preserve SPEC §5.2's reproducibility-via-controlled-
     * mirrors stance. That filter became untenable when Allay started
     * pulling loader libraries (e.g. Fabric's {@code sponge-mixin}, whose
     * POM declares Central transitives like {@code com.google.guava} and
     * {@code com.google.code.gson}). Whitelisting every group Mojang +
     * Fabric + ASM transitively need would be a maintenance burden that
     * breaks every time one of those publishers adds a new dep.
     *
     * <p>Removing the filter keeps Allay's "we register the repos
     * consumers need" promise without forcing the consumer to declare
     * {@code mavenCentral()} themselves. A consumer that wants tighter
     * reproducibility can still add an exclusive content filter on top
     * in their own build script — Allay isn't preventing that.
     */
    private static void addMavenCentral(Project project) {
        project.getRepositories().mavenCentral();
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
        String libraryId = properties.libraryId.getOrNull();
        LibraryIdentity libIdentity = (libraryId == null || libraryId.isBlank())
                ? null : LibraryIdentity.parse(libraryId);
        boolean useForLib = libIdentity != null
                && library.isActive(libraryId)
                && library.getLocal().getOrElse(false);
        boolean useForPlugin = properties.allayPluginMavenLocal.get();

        if (!useForLib && !useForPlugin) {
            return;
        }

        // Library identity is parameterized via the library_id property —
        // group can differ from Constants.GROUP if the library publishes
        // under a different prefix. resolvedArtifactIds folds in the
        // perLoader axis (the active loader id) and the transitive
        // module-dependency expansion.
        List<String> libraryArtifactIds = useForLib
                ? library.resolvedArtifactIds(libIdentity, activeLoader.id())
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
        addLauncherDependency(dependencies);
        addFabricInstallerLibraries(project, dependencies);
        addNeoForgeForgeUserdevLibraries(project, dependencies);
        addLoaderConditionalDependencies(project, dependencies);
    }

    /**
     * Add the active loader's launcher artifact on {@code implementation}
     * as a plain coordinate.
     *
     * <p>For NeoForge and Forge this resolves to the {@code universalJar}
     * variant — the patched-Minecraft+platform-classes JAR — which is
     * exactly what compile-time consumer code targeting
     * {@code net.neoforged.neoforge.*} / {@code net.minecraftforge.*}
     * needs to see. The launcher's own POM/module does NOT pull in the
     * loader's API libraries (FML, sponge-mixin, the event bus, etc.):
     * those live behind a separate capability
     * ({@code net.neoforged:neoforge-dependencies} on NeoForge) or
     * inside the {@code -userdev.jar} classifier (Forge has no Gradle
     * module at all). {@link #addNeoForgeForgeUserdevLibraries} fills
     * that gap by reading {@code config.json} from the userdev artifact
     * and declaring each entry as its own {@code implementation} dep.
     */
    private void addLauncherDependency(DependencyHandler dependencies) {
        String coord = activeLoader.launcherCoordinate(
                properties.loaderVersion.get(), properties.minecraftVersion.get());
        dependencies.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME, coord);
    }

    /**
     * For Fabric and Quilt, read the loader JAR's {@code fabric-installer.json}
     * resource via {@link FabricInstallerLibrariesValueSource} and declare
     * each library entry as an {@code implementation} dependency.
     *
     * <p>Why: {@code fabric-loader-X.pom} is a stub — Fabric's actual
     * compile-time library list (sponge-mixin, ASM, mixinextras, …) ships
     * inside the loader JAR. Without this read, every consumer's
     * {@code @Mixin} import fails because sponge-mixin is never on the
     * classpath.
     *
     * <p>The chicken-and-egg of "need the JAR resolved before reading it":
     * a detached configuration carries the loader coordinate; the
     * configuration's {@code getElements()} resolves on Provider chain
     * materialization (CC store time). The ValueSource fingerprints the
     * resolved JAR file as a build input, so a loader-version bump
     * invalidates the cache cleanly.
     */
    private void addFabricInstallerLibraries(Project project, DependencyHandler dependencies) {
        if (!activeLoader.fabricCompatibleAddons()) {
            // NeoForge / Forge ship their compile-time libraries inside a
            // -userdev.jar classifier; addNeoForgeForgeUserdevLibraries
            // handles them. No installer JSON to read here.
            return;
        }
        String coord = activeLoader.launcherCoordinate(
                properties.loaderVersion.get(), properties.minecraftVersion.get());

        // Detached configuration so the loader resolution doesn't pollute
        // any visible bucket. Resolved at Provider materialization time;
        // CC tracks the resolved JAR as a build input via the ValueSource.
        Configuration loaderResolver = project.getConfigurations()
                .detachedConfiguration(dependencies.create(coord));
        loaderResolver.setTransitive(false);  // we want just the loader JAR; transitives flow through their own deps

        Provider<List<String>> coords = project.getProviders().of(
                FabricInstallerLibrariesValueSource.class, spec ->
                        spec.parameters(p -> p.getFabricLoaderJar().fileProvider(
                                project.provider(() -> {
                                    java.util.Set<java.io.File> files = loaderResolver.getFiles();
                                    return files.isEmpty() ? null : files.iterator().next();
                                }))));

        // Add each installer-listed library as an implementation dep. Triggers
        // resolution of the ValueSource at config time — which in turn forces
        // the detached configuration to resolve. CC fingerprints both.
        for (String libCoord : coords.get()) {
            dependencies.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME, libCoord);
        }
    }

    /**
     * For NeoForge and Forge, resolve the {@code -userdev.jar} classifier
     * via {@link LoaderUserdevLibrariesValueSource} and declare each
     * library entry as an {@code implementation} dependency.
     *
     * <p>Why: a plain {@code implementation("net.neoforged:neoforge:V")}
     * only matches variants under the implicit
     * {@code net.neoforged:neoforge} capability. NeoForge's
     * {@code modDevApiElements} variant — the one carrying
     * {@code net.neoforged.fancymodloader:loader},
     * {@code net.fabricmc:sponge-mixin}, the event bus, ASM, mixinextras,
     * etc. — sits behind a different capability
     * ({@code net.neoforged:neoforge-dependencies}) so it never gets
     * selected. Forge doesn't even publish a Gradle module: its launcher
     * POM is a stub. In both cases, every consumer's
     * {@code import org.spongepowered.asm.mixin.*} fails to compile
     * because no JAR carrying that package is on the classpath.
     *
     * <p>The resolution: both loaders ship a {@code -userdev.jar}
     * containing a {@code config.json} with a {@code libraries} array
     * — the same library list ModDevGradle / ForgeGradle reads. Pulling
     * that list and declaring it directly bypasses the variant-selection
     * trap and works the same way for both loaders, including older
     * versions that may not publish Gradle module metadata at all.
     *
     * <p>Same chicken-and-egg shape as
     * {@link #addFabricInstallerLibraries}: a detached configuration
     * carries the userdev coordinate; its {@code getElements()} resolves
     * on Provider chain materialization. The ValueSource fingerprints
     * the resolved JAR file as a build input, so a loader-version bump
     * invalidates the cache cleanly.
     *
     * <p>Currently surfaces only the {@code libraries} entries.
     * Forge's {@code config.json} has an
     * {@code extraDependencies.compileOnly} block (e.g.
     * {@code mixinextras-common}) that is intentionally ignored — the
     * loader-specific {@code mixinextras-forge} / {@code mixinextras-neoforge}
     * already appears in {@code libraries}, so the common module is only
     * needed by code that explicitly targets common-only APIs. NeoForge's
     * {@code testLibraries} are likewise out of scope; the
     * {@code init_loader_testing} property already wires
     * {@code net.neoforged:testframework}.
     */
    private void addNeoForgeForgeUserdevLibraries(Project project, DependencyHandler dependencies) {
        if (activeLoader != LoaderProfile.NEOFORGE && activeLoader != LoaderProfile.FORGE) {
            return;
        }
        String coord = activeLoader.launcherCoordinate(
                properties.loaderVersion.get(), properties.minecraftVersion.get()) + ":userdev@jar";

        Configuration userdevResolver = project.getConfigurations()
                .detachedConfiguration(dependencies.create(coord));
        userdevResolver.setTransitive(false);

        Provider<List<String>> coords = project.getProviders().of(
                LoaderUserdevLibrariesValueSource.class, spec ->
                        spec.parameters(p -> p.getUserdevJar().fileProvider(
                                project.provider(() -> {
                                    // Wrap resolution in try/catch: a stub loader_version
                                    // (functional tests) or transient network error
                                    // returns null → ValueSource yields empty list →
                                    // no extra deps declared. The launcher dep itself
                                    // surfaces the version error later when
                                    // compileClasspath actually resolves.
                                    try {
                                        java.util.Set<java.io.File> files = userdevResolver.getFiles();
                                        return files.isEmpty() ? null : files.iterator().next();
                                    } catch (RuntimeException e) {
                                        return null;
                                    }
                                }))));

        for (String libCoord : coords.get()) {
            dependencies.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME, libCoord);
        }
    }

    /**
     * Loader-conditional dependencies driven by gradle.properties opt-ins —
     * the Fabric API, ModMenu, DevLogin, QSL, and the per-loader JUnit
     * testing harness. Gated by both the property's presence AND the
     * active loader (most are Fabric/Quilt-only since NeoForge/Forge bundle
     * the equivalents into their launcher artifact).
     */
    private void addLoaderConditionalDependencies(Project project, DependencyHandler dependencies) {
        // Per-loader JUnit testing harness when init_loader_testing=true.
        // Fabric: net.fabricmc:fabric-loader-junit. NeoForge: net.neoforged:testframework.
        // Forge: net.minecraftforge:testframework. Quilt: piggybacks on the Fabric harness
        // because Quilt loader is binary-compatible with Fabric.
        if (properties.initLoaderTesting.get()) {
            String testCoord = switch (activeLoader) {
                case FABRIC -> Constants.fabricLoaderJUnitCoordinates(properties.loaderVersion.get());
                case NEOFORGE -> Constants.neoforgeTestFrameworkCoordinates(properties.loaderVersion.get());
                case FORGE -> Constants.forgeTestFrameworkCoordinates(properties.loaderVersion.get());
                case QUILT -> Constants.quiltLoaderJUnitCoordinates(properties.loaderVersion.get());
            };
            dependencies.add(JavaPlugin.TEST_IMPLEMENTATION_CONFIGURATION_NAME, testCoord);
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
