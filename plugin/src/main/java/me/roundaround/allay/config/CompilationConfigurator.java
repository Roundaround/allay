package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import me.roundaround.allay.Constants;
import me.roundaround.allay.dsl.AllayExtension;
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
 * <p>The afterEvaluate split exists for the optional add-on dependency
 * registration (Fabric API, ModMenu, DevLogin, QSL, the per-loader JUnit
 * harness) — those are gated on {@code allay { … }} DSL state that only
 * exists after the build script body runs. Repository registration also
 * happens in afterEvaluate so the optional Maven Local carve-out for
 * the plugin itself sees the final property values. SPEC §5.2.
 */
public final class CompilationConfigurator implements Configurator {

    private final AllayProperties properties;
    /**
     * Active loader for this subproject — non-null for per-loader projects,
     * {@code null} for TR-003 loader-neutral library subprojects (which have
     * no loader axis). Every loader-axis-dependent code path in this
     * configurator guards on {@code activeLoader != null}: the loader's
     * official Maven repo, the ModMenu repo gate, the launcher dependency,
     * the per-loader installer / userdev libraries, and the per-loader
     * conditional add-on dependencies all skip when null.
     */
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
            addConditionalDependencies(p, extension);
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

        // TR-017 loader-neutral library mode: put a curated sponge-mixin on
        // compileOnly so library subprojects with @Mixin classes (Trove's
        // `gui`) actually compile. Per-loader subprojects pick up
        // sponge-mixin via the loader's installer-libs / userdev path (see
        // addFabricInstallerLibraries / addNeoForgeForgeUserdevLibraries),
        // which runs only when activeLoader != null. The version pinned in
        // Constants matches the curated Fabric loader's bundled version so
        // the compile-time mixin API matches the runtime mixin API; bump
        // them in lockstep.
        if (activeLoader == null) {
            dependencies.add(JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME,
                    Constants.LOADER_NEUTRAL_MIXIN_COORDINATE);
            dependencies.add(JavaPlugin.TEST_COMPILE_ONLY_CONFIGURATION_NAME,
                    Constants.LOADER_NEUTRAL_MIXIN_COORDINATE);
        }
    }

    private void addRepositories(Project project, AllayExtension extension) {
        RepositoryHandler repositories = project.getRepositories();

        // Optional self-hosted Maven (SPEC §5.2 / §3.2). Registered only when
        // `selfHostedMavenUrl` is set — the plugin no longer ships with a
        // single-tenant default (was the hard-coded Roundaround Maven prior
        // to AL-006).
        if (properties.hasSelfHostedMaven()) {
            repositories.maven(repo -> {
                repo.setName(properties.selfHostedMavenName.get());
                repo.setUrl(properties.selfHostedMavenUrl.get());
            });
        }

        // The active loader's official Maven (FabricMC for fabric, NeoForged for neoforge,
        // MinecraftForge for forge, QuiltMC for quilt) — required to resolve the launcher
        // dep (SPEC §5.2 + §5.3). Skipped in TR-003 loader-neutral library mode (no axis
        // to pick a loader Maven from; the loader-neutral subproject doesn't pull the
        // launcher dep either).
        if (activeLoader != null) {
            repositories.maven(repo -> {
                repo.setName(activeLoader.repoName());
                repo.setUrl(activeLoader.repoUrl());
            });
        }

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

        // TR-017 loader-neutral library mode: the FabricMC Maven hosts
        // sponge-mixin (the only coord this mode pulls beyond Jetbrains
        // annotations + plugin API + Mojang libs). Pair with the
        // LOADER_NEUTRAL_MIXIN_COORDINATE dep added in addBaseDependencies.
        // Per-loader subprojects pick this repo up via the activeLoader
        // branch above when their loader is Fabric, or via their own
        // loader's Maven when it's NeoForge / Forge (which serve their
        // own sponge-mixin mirrors). The includeGroup filter scopes the
        // FabricMC repo to net.fabricmc artifacts only so it doesn't
        // shadow other deps.
        if (activeLoader == null) {
            repositories.maven(repo -> {
                repo.setName("FabricMC");
                repo.setUrl("https://maven.fabricmc.net/");
                repo.content(content -> content.includeGroup("net.fabricmc"));
            });
        }

        // ModMenu only exists on the Fabric-compatible side of the ecosystem.
        // Loader-neutral subprojects don't pull ModMenu either.
        if (activeLoader != null && properties.modMenuVersion.isPresent() && activeLoader.fabricCompatibleAddons()) {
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
     * Add Maven Local with an exclusive content filter restricted to
     * Allay's own artifact + plugin marker when
     * {@code allay_plugin_maven_local=true}. The exclusivity is critical:
     * an unrestricted Maven Local would shadow every transitive dependency
     * and break reproducibility (SPEC §5.2).
     *
     * <p>The bundled library is NOT carved into this filter — repository
     * selection for the library lives in the consumer's own
     * {@code repositories { … }} block (SPEC §4.1, §5.4). Allay used to
     * pin {@code mavenLocal()} for the library via a {@code library.local}
     * flag; that flag was retired once the library became an ordinary
     * Gradle dep on the {@code {libId}Bundle} configuration, since the
     * consumer now manages its own repository chain the same way they do
     * for any other dep.
     */
    private void addOptionalMavenLocal(Project project, AllayExtension extension) {
        if (!properties.allayPluginMavenLocal.get()) {
            return;
        }
        project.getRepositories().exclusiveContent(def -> {
            def.forRepository(project.getRepositories()::mavenLocal);
            def.filter(content -> {
                content.includeModule(Constants.GROUP, Constants.ARTIFACT);
                content.includeGroup(Constants.PLUGIN_MARKER_GROUP);
            });
        });
    }

    private void addConditionalDependencies(Project project, AllayExtension extension) {
        // TR-003 loader-neutral library mode: no loader axis, no launcher dep,
        // no per-loader installer / userdev libraries, no per-loader add-ons.
        // The whole conditional-deps block is loader-axis-dependent — skip
        // wholesale when activeLoader is null. JetBrains annotations + plugin
        // API are added unconditionally in addBaseDependencies() (no
        // loader-axis guard there); those are what loader-neutral subprojects
        // need plus whatever the GameArtifactConfigurator / PatchGameJar
        // configurators contribute via the `minecraft` configuration.
        if (activeLoader == null) {
            return;
        }

        DependencyHandler dependencies = project.getDependencies();

        // The active loader's launcher artifact is always added — it's the entry point
        // every consumer mod runs through (SPEC §5.3). Coordinate varies per loader:
        // net.fabricmc:fabric-loader, net.neoforged:neoforge, net.minecraftforge:forge,
        // org.quiltmc:quilt-loader.
        addLauncherDependency(dependencies, extension);
        addFabricInstallerLibraries(project, dependencies, extension);
        addNeoForgeForgeUserdevLibraries(project, dependencies, extension);
        addLoaderConditionalDependencies(project, dependencies, extension);
    }

    /**
     * Resolve the configuration name a "main-scope" dependency should land
     * on based on whether the project is in library mode (SPEC §4.5 +
     * §5.3). Library mode flips {@code implementation} →
     * {@code compileOnly} + {@code testCompileOnly} + {@code testRuntimeOnly}
     * so the published POM stays clean of loader / game / mixin / addon
     * deps (a downstream consumer's {@code {libId}Bundle} resolution closure
     * would otherwise transitively pull them in via the library's POM).
     *
     * <p>The three test scopes restore compile + runtime visibility within
     * the library project itself: {@code testCompileOnly} so a test that
     * imports loader-only types compiles, {@code testRuntimeOnly} so the
     * library's own tests can actually invoke loader code. {@code compileOnly}
     * by itself doesn't propagate to either test classpath (test source
     * configurations don't extend main's {@code compileOnly}).
     *
     * <p>For library-mode {@code runClient}/{@code runServer}, see
     * {@code RunConfigConfigurator} — it augments the JavaExec classpath
     * with {@code compileClasspath} so the same compileOnly deps are
     * resolvable at task-execution time.
     */
    private static void addLibraryAwareMainScopeDep(
            DependencyHandler dependencies, AllayExtension extension, String coord) {
        if (extension.isConfiguredForLibrary()) {
            dependencies.add(JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME, coord);
            dependencies.add(JavaPlugin.TEST_COMPILE_ONLY_CONFIGURATION_NAME, coord);
            dependencies.add(JavaPlugin.TEST_RUNTIME_ONLY_CONFIGURATION_NAME, coord);
        } else {
            dependencies.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME, coord);
        }
    }

    /**
     * Add the active loader's launcher artifact as a plain coordinate via
     * {@link #addLibraryAwareMainScopeDep} — {@code implementation} in
     * consumer mode, {@code compileOnly} + {@code testCompileOnly} +
     * {@code testRuntimeOnly} in library mode (§5.3.1).
     *
     * <p>For NeoForge and Forge this needs to resolve to the universal
     * jar — the patched-Minecraft+platform-classes JAR carrying
     * compile-time consumer code's
     * {@code net.neoforged.neoforge.*} / {@code net.minecraftforge.*}
     * targets. The two loaders publish that jar differently:
     *
     * <ul>
     *   <li><b>NeoForge:</b> {@code net.neoforged:neoforge:V}'s default
     *       classifier IS the universal jar
     *       ({@link LoaderProfile#launcherClassifier()} returns
     *       {@code null}) — a plain coord suffices.</li>
     *   <li><b>Forge:</b> {@code net.minecraftforge:forge:V}'s POM has
     *       {@code <packaging>pom</packaging>} with no
     *       {@code <dependencies>}; the actual classes ship at the
     *       {@code :universal} classifier
     *       ({@link LoaderProfile#launcherClassifier()} returns
     *       {@code "universal"}). Without appending the classifier,
     *       every consumer compile against a Forge-event API fails with
     *       "package net.minecraftforge.event does not exist".</li>
     * </ul>
     *
     * <p>The launcher's own POM/module does NOT pull in the loader's
     * API libraries (FML, sponge-mixin, the event bus, etc.): those
     * live behind a separate capability
     * ({@code net.neoforged:neoforge-dependencies} on NeoForge) or
     * inside the {@code -userdev.jar} classifier (Forge has no Gradle
     * module at all). {@link #addNeoForgeForgeUserdevLibraries} fills
     * that gap by reading {@code config.json} from the userdev artifact
     * and declaring each entry as its own main-scope dep.
     */
    private void addLauncherDependency(DependencyHandler dependencies, AllayExtension extension) {
        // Always add the launcher Maven coord. NeoForge / Forge need it
        // on compileClasspath because their launch profile's libraries[]
        // does not reference neoforge-universal.jar (FML loads it via
        // the modular layer at runtime, not as a compile library);
        // without the explicit coord, consumer source fails to import
        // {@code net.neoforged.neoforge.registries.DeferredRegister}
        // and friends. Fabric is fine with both copies on compile —
        // identical SHAs, no compile-time duplicate detection — and the
        // runtime duplicate is suppressed by
        // {@code RunConfigConfigurator}'s artifactView filter that
        // strips {@code net.fabricmc} from the run-task classpath.
        // resolvedLoaderVersion() applies the AL-010 sentinel resolution
        // (loader_version=latest → curated table lookup); see
        // AllayProperties#resolvedLoaderVersion javadoc for the contract.
        String coord = activeLoader.launcherCoordinate(
                properties.resolvedLoaderVersion().get(), properties.loaderMcSegment.get());
        String classifier = activeLoader.launcherClassifier();
        if (classifier != null) {
            coord = coord + ":" + classifier;
        }
        addLibraryAwareMainScopeDep(dependencies, extension, coord);
    }

    /**
     * For Fabric and Quilt, read the loader JAR's {@code fabric-installer.json}
     * resource via {@link FabricInstallerLibrariesValueSource} and declare
     * each library entry as a main-scope dependency via
     * {@link #addLibraryAwareMainScopeDep}.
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
    private void addFabricInstallerLibraries(Project project, DependencyHandler dependencies, AllayExtension extension) {
        if (!activeLoader.fabricCompatibleAddons()) {
            // NeoForge / Forge ship their compile-time libraries inside a
            // -userdev.jar classifier; addNeoForgeForgeUserdevLibraries
            // handles them. No installer JSON to read here.
            return;
        }
        // Both Fabric and Quilt go through this path. The Fabric
        // production install also provides these libraries (sponge-mixin
        // / ASM / mixinextras / intermediary) via parseLaunchProfile,
        // so on Fabric they are present on the classpath twice — same
        // SHAs, no compile-time issue. The runtime duplicate is
        // suppressed by RunConfigConfigurator's artifactView filter that
        // strips {@code net.fabricmc} from the run-task classpath.
        String coord = activeLoader.launcherCoordinate(
                properties.resolvedLoaderVersion().get(), properties.loaderMcSegment.get());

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

        // Add each installer-listed library as a main-scope dep. Triggers
        // resolution of the ValueSource at config time — which in turn forces
        // the detached configuration to resolve. CC fingerprints both.
        // Library mode routes through compileOnly + test scopes for POM
        // hygiene; see addLibraryAwareMainScopeDep.
        for (String libCoord : coords.get()) {
            addLibraryAwareMainScopeDep(dependencies, extension, libCoord);
        }
    }

    /**
     * For NeoForge and Forge, resolve the {@code -userdev.jar} classifier
     * via {@link LoaderUserdevLibrariesValueSource} and declare each
     * library entry as a main-scope dependency via
     * {@link #addLibraryAwareMainScopeDep}.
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
    private void addNeoForgeForgeUserdevLibraries(Project project, DependencyHandler dependencies, AllayExtension extension) {
        if (activeLoader != LoaderProfile.NEOFORGE && activeLoader != LoaderProfile.FORGE) {
            return;
        }
        String coord = activeLoader.launcherCoordinate(
                properties.resolvedLoaderVersion().get(), properties.loaderMcSegment.get()) + ":userdev@jar";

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
            addLibraryAwareMainScopeDep(dependencies, extension, libCoord);
        }
    }

    /**
     * Loader-conditional dependencies driven by gradle.properties opt-ins —
     * the Fabric API, ModMenu, DevLogin, QSL, and the per-loader JUnit
     * testing harness. Gated by both the property's presence AND the
     * active loader (most are Fabric/Quilt-only since NeoForge/Forge bundle
     * the equivalents into their launcher artifact).
     *
     * <p>Main-scope deps (Fabric API, DevLogin, QSL, and ModMenu when it
     * isn't already on {@code compileOnly}) route through
     * {@link #addLibraryAwareMainScopeDep} so library-mode projects keep
     * their published POMs clean (§5.3.1). The test-framework dep stays
     * on {@code testImplementation} in either mode — test scopes never
     * reach the published POM.
     */
    private void addLoaderConditionalDependencies(Project project, DependencyHandler dependencies, AllayExtension extension) {
        // Per-loader JUnit testing harness when init_loader_testing=true.
        // Fabric: net.fabricmc:fabric-loader-junit. NeoForge: net.neoforged:testframework.
        // Forge: net.minecraftforge:testframework. Quilt: piggybacks on the Fabric harness
        // because Quilt loader is binary-compatible with Fabric.
        //
        // Always on testImplementation regardless of library mode — test
        // configurations don't contribute to the published POM, so a
        // library can use the harness for its own tests without leaking it.
        if (properties.initLoaderTesting.get()) {
            // resolvedLoaderVersion() — sentinel resolution; see AL-010.
            String loaderVersion = properties.resolvedLoaderVersion().get();
            String testCoord = switch (activeLoader) {
                case FABRIC -> Constants.fabricLoaderJUnitCoordinates(loaderVersion);
                case NEOFORGE -> Constants.neoforgeTestFrameworkCoordinates(loaderVersion);
                case FORGE -> Constants.forgeTestFrameworkCoordinates(loaderVersion);
                case QUILT -> Constants.quiltLoaderJUnitCoordinates(loaderVersion);
            };
            dependencies.add(JavaPlugin.TEST_IMPLEMENTATION_CONFIGURATION_NAME, testCoord);
        }

        // Fabric API — Fabric/Quilt only (Quilt is Fabric-API-compatible). NeoForge/Forge
        // bundle their API into the loader artifact itself, so there's no analog.
        // .isPresent() gate stays on the raw Provider so a =latest sentinel is
        // honored without forcing the curated-table resolver before MC version
        // validation has run.
        if (properties.fabricVersion.isPresent() && activeLoader.fabricCompatibleAddons()) {
            addLibraryAwareMainScopeDep(dependencies, extension,
                    Constants.fabricApiCoordinates(
                            properties.resolvedFabricVersion().get(),
                            properties.minecraftVersion.get()));
        }

        // ModMenu — Fabric/Quilt only. In library mode, the dep flows through
        // the library-aware helper regardless of {@code mod_menu_compile_only}
        // (a library's POM should never carry ModMenu as a runtime dep — that
        // ModMenu screen is a Fabric-only consumer concern); the consumer-facing
        // toggle is only relevant when this project is NOT a library itself.
        if (properties.modMenuVersion.isPresent() && activeLoader.fabricCompatibleAddons()) {
            String modMenuCoord = Constants.modMenuCoordinates(properties.resolvedModMenuVersion().get());
            if (extension.isConfiguredForLibrary()) {
                addLibraryAwareMainScopeDep(dependencies, extension, modMenuCoord);
            } else {
                String configuration = properties.modMenuCompileOnly.get()
                        ? JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME
                        : JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME;
                dependencies.add(configuration, modMenuCoord);
            }
        }

        // DevLogin was a Fabric/Quilt-only runtime mod that intercepted the
        // launcher's auth handshake; superseded by Allay's build-time auth
        // path (:allayLogin + :runClientAuthenticated, SPEC §5.12) which
        // works on every loader without shipping a runtime mod.

        // QSL is a Quilt-only optional add-on. Stretch goal — the artifact coordinate
        // is a placeholder until verified against a real Quilt consumer.
        if (properties.qslVersion.isPresent() && activeLoader == LoaderProfile.QUILT) {
            addLibraryAwareMainScopeDep(dependencies, extension,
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
