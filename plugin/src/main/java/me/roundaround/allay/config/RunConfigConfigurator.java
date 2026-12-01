package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.auth.AllayLoginTask;
import me.roundaround.allay.auth.AllayLogoutTask;
import me.roundaround.allay.auth.AllayWhoamiTask;
import me.roundaround.allay.auth.AuthenticatedRunArgsProvider;
import me.roundaround.allay.auth.CredentialsStore;
import me.roundaround.allay.auth.MicrosoftAuthClient;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.RuleEvaluator;
import me.roundaround.allay.install.InstallLoaderHeadlessTask;
import me.roundaround.allay.install.ParseLaunchProfileTask;
import me.roundaround.allay.install.ParseServerArgsTask;
import me.roundaround.allay.properties.LoaderUserdevRunsValueSource;
import me.roundaround.allay.runs.GenerateRunConfigsTask;
import me.roundaround.allay.runs.LaunchProfileArgs;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.runs.RunConfigSpec;
import me.roundaround.allay.runs.RunConfigTokens;
import me.roundaround.allay.runs.UserdevRunConfig;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.FileSystemLocation;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetOutput;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.process.CommandLineArgumentProvider;

import java.io.File;
import java.io.Serializable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

/**
 * Registers the canonical {@code runClient} / {@code runServer} +
 * authenticated {@code runClientAuthenticated} {@link JavaExec} tasks
 * for the configured loader, plus the {@link GenerateRunConfigsTask
 * generateRunConfigs} task that emits IDE run-config files and the
 * three account-management tasks ({@code allayLogin} /
 * {@code allayLogout} / {@code allayWhoami}).
 *
 * <p>The placeholder {@code runClient} keeps the Mojang-style fallback
 * args ({@code --username Player --accessToken 0}) so a fresh checkout
 * launches without any auth ceremony. {@code runClientAuthenticated}
 * is the loader-agnostic build-time-auth sibling: it consumes the
 * cached credentials at
 * {@code {gradleUserHome}/caches/allay/auth/credentials.json}, refreshes
 * the Microsoft / Mojang token chain at task-execution time via
 * {@link AuthenticatedRunArgsProvider}, and substitutes the real
 * identity into the launch args. Sign in once per machine with
 * {@code :allayLogin}; every Allay project on the box then shares the
 * login. This replaces the retired DevLogin path which only worked on
 * Fabric because it relied on a runtime mod intercepting the launcher
 * process.
 *
 * <p>For Fabric, the launch layout is the simple "main class is the
 * launcher" form — {@link LoaderProfile#clientMainClass()} drives
 * {@code mainClass}, the legacy hand-rolled program-args set
 * ({@code --gameDir}, {@code --assetIndex}, …) goes on the args list,
 * and the dev marker flows through a JVM arg.
 *
 * <p>For NeoForge and Forge, the userdev artifact's {@code config.json}
 * carries a {@code runs.{client,server}} block with the loader's actual
 * startup contract: main class, JVM args, system properties, templated
 * program args, env-var map. The block is surfaced via
 * {@link LoaderUserdevRunsValueSource}; when it parses cleanly, every
 * one of those fields wins over the {@link LoaderProfile} fallback.
 */
public final class RunConfigConfigurator implements Configurator {

    static final String DISABLE_FORGE_EARLY_WINDOW_TASK = "disableForgeEarlyWindow";

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public RunConfigConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        Path cacheRoot = project.getGradle().getGradleUserHomeDir().toPath()
                .resolve("caches/allay/game");
        GameCachePaths paths = GameCachePaths.under(cacheRoot);
        String version = properties.minecraftVersion.get();
        String currentOs = RuleEvaluator.OsInfo.current().name();

        File runDir = new File(project.getProjectDir(), "run");
        File nativesDir = paths.nativesDir(version, currentOs).toFile();
        File assetsDir = cacheRoot.resolve("assets").toFile();
        File versionMetadataFile = paths.versionMetadata(version).toFile();

        Path authDir = CredentialsStore.defaultAuthDir(
                project.getGradle().getGradleUserHomeDir().toPath());
        Path credentialsFile = new CredentialsStore(authDir).credentialsFile();

        TaskProvider<Task> assembleTask = project.getTasks().named("assemble");
        // fetchAssets / extractNatives are hoisted to the root project (see
        // GameArtifactConfigurator's "Multi-subproject hoisting" javadoc), so
        // look them up there rather than on the current project — in a
        // single-project build rootProject == project so the lookup still
        // works either way.
        TaskProvider<Task> fetchAssetsTask = project.getRootProject().getTasks()
                .named("fetchAssets");
        TaskProvider<Task> extractNativesTask = project.getRootProject().getTasks()
                .named("extractNatives");
        TaskProvider<Task> fetchVersionMetadataTask = project.getRootProject().getTasks()
                .named("fetchVersionMetadata");

        SourceSet mainSourceSet = project.getExtensions()
                .getByType(JavaPluginExtension.class)
                .getSourceSets()
                .getByName(SourceSet.MAIN_SOURCE_SET_NAME);
        SourceSetOutput mainOutput = mainSourceSet.getOutput();
        // CC-safe FileCollection — captured on the provider/callable instances
        // below as a snapshot of the source-roots query.
        FileCollection sourceRoots = mainOutput.getClassesDirs().plus(
                project.files((Callable<File>) mainOutput::getResourcesDir));

        // The userdev artifact lives in NeoForge's Maven, which Allay's
        // ResourcesConfigurator registers in afterEvaluate. We therefore
        // can't resolve userdev at plugin-apply time — the detached
        // configuration would silently fail and the run-config fallback
        // path would kick in for every NeoForge / Forge consumer. Cache
        // the lookup behind a Provider so it materializes lazily; each
        // task's register-configure action calls runsProvider.get() and
        // gets the resolved Map post-afterEvaluate.
        Provider<Map<String, UserdevRunConfig>> runsProvider =
                project.provider(() -> resolveUserdevRuns(project));

        // Build the spec list once — drives generateRunConfigs's IDE
        // emission. The authenticated sibling rides as a separate spec
        // with LaunchStyle.GRADLE_TASK so the emitted IDE configs invoke
        // `./gradlew :runClientAuthenticated` (and the token-refresh
        // inside AuthenticatedRunArgsProvider runs at task time).
        Provider<List<RunConfigSpec>> specsProvider = project.provider(() -> {
            Map<String, UserdevRunConfig> userdev = runsProvider.get();
            UserdevRunConfig client = userdev.getOrDefault("client", UserdevRunConfig.empty());
            UserdevRunConfig server = userdev.getOrDefault("server", UserdevRunConfig.empty());

            List<RunConfigSpec> specs = new ArrayList<>(6);
            specs.add(buildSpec(project, RunConfigSpec.Kind.CLIENT, "runClient",
                    "client", client, runDir, version));
            specs.add(buildSpec(project, RunConfigSpec.Kind.SERVER, "runServer",
                    "server", server, runDir, version));
            specs.add(buildAuthenticatedSpec(project, "runClientAuthenticated",
                    "client (authenticated)"));
            // No-mod siblings. The JavaExec side omits the consumer
            // source-set output + libBundle from the classpath
            // (registerJavaExecTask's noMod=true branch), but if the IDE
            // emission stayed Application-style the IDE would rebuild
            // classpath from the module's mainSourceSet at launch time and
            // pull the mod back in. Emit as GRADLE_TASK so IntelliJ /
            // Eclipse-Buildship invoke `./gradlew :runClient[Server]NoMod`,
            // which already produces the correct exclusion. Same trade as
            // `runClientAuthenticated` above: slightly slower IDE launch
            // (Gradle init) and no in-IDE debugger attach (use
            // `--debug-jvm`), but a guaranteed-correct classpath. VS Code
            // skips GRADLE_TASK specs entirely (see VsCodeRunConfigWriter)
            // — the consumer can invoke via the vscode-gradle task picker.
            specs.add(buildNoModSpec(project, RunConfigSpec.Kind.CLIENT,
                    "runClientNoMod", "client (no mod)"));
            specs.add(buildNoModSpec(project, RunConfigSpec.Kind.SERVER,
                    "runServerNoMod", "server (no mod)"));
            specs.add(buildNoModAuthenticatedSpec(project, "runClientNoModAuthenticated",
                    "client (no mod, authenticated)"));
            return specs;
        });

        // Forge's fmlearlydisplay inits GLFW before MC's
        // GLX._initGlfw can hint GLFW_PLATFORM_X11, crashing on
        // Wayland. Disable the splash via fml.toml on Linux when the
        // opt-out property is true (default).
        if (activeLoader == LoaderProfile.FORGE
                && properties.forgeDisableEarlyWindow.get()
                && "linux".equalsIgnoreCase(currentOs)) {
            File fmlToml = new File(new File(runDir, "config"), "fml.toml");
            project.getTasks().register(
                    DISABLE_FORGE_EARLY_WINDOW_TASK,
                    me.roundaround.allay.gamepatch.DisableForgeEarlyWindowTask.class,
                    task -> task.getFmlTomlFile().fileValue(fmlToml));
        }

        registerJavaExecTask(project, "runClient", RunConfigSpec.Kind.CLIENT,
                runsProvider, runDir, nativesDir, assetsDir, versionMetadataFile,
                sourceRoots, version, assembleTask, fetchAssetsTask, extractNativesTask,
                /*authenticated*/ false, credentialsFile, /*noMod*/ false);

        registerJavaExecTask(project, "runServer", RunConfigSpec.Kind.SERVER,
                runsProvider, runDir, nativesDir, assetsDir, versionMetadataFile,
                sourceRoots, version, assembleTask, fetchAssetsTask, extractNativesTask,
                /*authenticated*/ false, credentialsFile, /*noMod*/ false);

        // Loader-agnostic authenticated sibling. Always registered — no
        // per-loader gate. Fails at task-execution time with an actionable
        // "run :allayLogin" message if the user invokes it without
        // credentials cached.
        registerJavaExecTask(project, "runClientAuthenticated", RunConfigSpec.Kind.CLIENT,
                runsProvider, runDir, nativesDir, assetsDir, versionMetadataFile,
                sourceRoots, version, assembleTask, fetchAssetsTask, extractNativesTask,
                /*authenticated*/ true, credentialsFile, /*noMod*/ false);

        // No-mod siblings of runClient / runServer. Same JavaExec
        // shape but with the consumer's source-set output omitted from the
        // classpath, so the loader still launches and discovers built-in
        // mods (loader itself, runtime libraries) but does NOT find the
        // consumer's fabric.mod.json / @Mod entry. Useful for A/B repros
        // ("is this the mod's fault?") and for verifying configuration-
        // screen / KeyMapping registration behavior survives without the
        // consumer mod in the mix.
        registerJavaExecTask(project, "runClientNoMod", RunConfigSpec.Kind.CLIENT,
                runsProvider, runDir, nativesDir, assetsDir, versionMetadataFile,
                sourceRoots, version, assembleTask, fetchAssetsTask, extractNativesTask,
                /*authenticated*/ false, credentialsFile, /*noMod*/ true);

        // No-mod + authenticated: the consumer mod is pruned from run/mods
        // (noMod) AND the cached Microsoft account is used (authenticated) — for
        // reproducing an account-only issue against a clean, mod-free client.
        // Same "run :allayLogin once" failure mode as runClientAuthenticated.
        registerJavaExecTask(project, "runClientNoModAuthenticated", RunConfigSpec.Kind.CLIENT,
                runsProvider, runDir, nativesDir, assetsDir, versionMetadataFile,
                sourceRoots, version, assembleTask, fetchAssetsTask, extractNativesTask,
                /*authenticated*/ true, credentialsFile, /*noMod*/ true);

        registerJavaExecTask(project, "runServerNoMod", RunConfigSpec.Kind.SERVER,
                runsProvider, runDir, nativesDir, assetsDir, versionMetadataFile,
                sourceRoots, version, assembleTask, fetchAssetsTask, extractNativesTask,
                /*authenticated*/ false, credentialsFile, /*noMod*/ true);

        // Game-test siblings of runClient / runServer. These are deliberately
        // the IDENTICAL launch (same classpath / main / args, mod loaded) —
        // GameTestConfigurator layers the test concern on top in afterEvaluate
        // (group → "allay test", the -Dtrove.gametest.* system properties that
        // tell trove-gametest's onStart / server bootstrap to run the scanned
        // @ClientGameTest / @ServerGameTest classes and exit, and the
        // dependsOn(processAnnotations) that supplies their FQNs). Registered
        // here because this configurator owns the run-launch machinery; see
        // GameTestConfigurator for the wiring.
        //
        // Skipped in library mode: a libraryMode() project IS the game-test
        // harness library (or another shared library) — it hosts no @GameTest
        // classes and has no consumer to provide the relocated trove-common its
        // harness entrypoint needs at runtime, so the launch could only crash
        // (NoClassDefFoundError) on an empty gametestShadowJar. The whole
        // gametest pipeline (these tasks + GameTestConfigurator's scan / shadow
        // jar / wiring) is a consumer concern. runClient / runServer above are
        // kept so the library project itself stays launchable (see
        // restoreLibraryRunnability).
        //
        // Deferred to afterEvaluate because libraryMode() is a DSL call in the
        // consumer's `allay { }` block, which Gradle evaluates AFTER this
        // plugin-apply runs — so isLibraryMode() reads its default (false) at
        // apply time and is only reliable here. Registering tasks in
        // afterEvaluate is fine: it completes before Gradle computes the task
        // graph. GameTestConfigurator's afterEvaluate (registered later in the
        // configurator list, so it runs after this one) then wires these tasks,
        // and likewise no-ops in library mode.
        project.afterEvaluate(p -> {
            if (p.getExtensions().getByType(AllayExtension.class).isLibraryMode()) {
                return;
            }
            registerJavaExecTask(p, "runClientGameTests", RunConfigSpec.Kind.CLIENT,
                    runsProvider, runDir, nativesDir, assetsDir, versionMetadataFile,
                    sourceRoots, version, assembleTask, fetchAssetsTask, extractNativesTask,
                    /*authenticated*/ false, credentialsFile, /*noMod*/ false);

            registerJavaExecTask(p, "runServerGameTests", RunConfigSpec.Kind.SERVER,
                    runsProvider, runDir, nativesDir, assetsDir, versionMetadataFile,
                    sourceRoots, version, assembleTask, fetchAssetsTask, extractNativesTask,
                    /*authenticated*/ false, credentialsFile, /*noMod*/ false);

            // Two-process integration: the client half. Registered as a plain
            // CLIENT launch (so it gets the full client classpath + the
            // consumer-mod staging into the shared run/mods); GameTestConfigurator
            // turns it into the orchestrator — client-integration mode pointed at a
            // background dedicated server (reusing runServer) — in afterEvaluate.
            registerJavaExecTask(p, "runIntegrationTests", RunConfigSpec.Kind.CLIENT,
                    runsProvider, runDir, nativesDir, assetsDir, versionMetadataFile,
                    sourceRoots, version, assembleTask, fetchAssetsTask, extractNativesTask,
                    /*authenticated*/ false, credentialsFile, /*noMod*/ false);
        });

        // Account-management tasks. Stateless w.r.t. the project; they
        // operate on the global credentials cache. Registered on every
        // Allay-applied project so any of them is invocable via
        // `:allayLogin` regardless of which subproject is current.
        project.getTasks().register("allayLogin", AllayLoginTask.class, task -> {
            task.getAuthDir().set(authDir.toString());
            task.getClientId().set(MicrosoftAuthClient.DEFAULT_CLIENT_ID);
        });
        project.getTasks().register("allayLogout", AllayLogoutTask.class, task ->
                task.getAuthDir().set(authDir.toString()));
        project.getTasks().register("allayWhoami", AllayWhoamiTask.class, task ->
                task.getAuthDir().set(authDir.toString()));

        project.getTasks().register("generateRunConfigs", GenerateRunConfigsTask.class, task -> {
            task.setGroup(AllayTaskGroups.SETUP);
            task.setDescription(
                    "Writes IDE run configurations (IntelliJ XML, Eclipse .launch, "
                            + "VS Code launch.json) for every Allay-registered run config.");
            task.getSpecs().set(specsProvider);
            task.getRootProjectDir().set(project.getRootProject().getLayout().getProjectDirectory());
            task.getProjectDir().set(project.getLayout().getProjectDirectory());
            task.getProjectName().set(project.getName());
            task.getIdeaModuleName().set(project.provider(() -> ideaModuleName(project)));
            task.getVersionMetadataFile().set(project.getLayout().file(
                    project.provider(() -> versionMetadataFile)));
            task.getSourceRoots().from(sourceRoots);
            task.getAssetsDirPath().set(assetsDir.getAbsolutePath());
            task.getNativesDirPath().set(nativesDir.getAbsolutePath());
            task.getMinecraftVersion().set(version);
            // IDE marker files: declared as inputs so a fresh `.idea/` /
            // `.project` / `.vscode/` triggers a re-run. Use file paths
            // (the marker file itself) rather than the dir contents to
            // keep fingerprinting cheap.
            task.getIdeMarkerFiles().from(
                    new File(project.getRootProject().getProjectDir(), ".idea"),
                    new File(project.getProjectDir(), ".project"),
                    new File(project.getRootProject().getProjectDir(), ".vscode"));
            // Need the version metadata on disk before we can read the
            // assetIndex.id token at task time.
            task.dependsOn(fetchVersionMetadataTask);
        });
    }

    private void registerJavaExecTask(
            Project project,
            String taskName,
            RunConfigSpec.Kind kind,
            Provider<Map<String, UserdevRunConfig>> runsProvider,
            File runDir,
            File nativesDir,
            File assetsDir,
            File versionMetadataFile,
            FileCollection sourceRoots,
            String minecraftVersion,
            TaskProvider<Task> assembleTask,
            TaskProvider<Task> fetchAssetsTask,
            TaskProvider<Task> extractNativesTask,
            boolean authenticated,
            Path credentialsFile,
            boolean noMod) {
        boolean gameTestRun = taskName.equals("runClientGameTests")
                || taskName.equals("runServerGameTests")
                || taskName.equals(GameTestConfigurator.RUN_INTEGRATION_TESTS_TASK);
        project.getTasks().register(taskName, JavaExec.class, task -> {
            UserdevRunConfig userdev = runsProvider.get().getOrDefault(
                    kind == RunConfigSpec.Kind.CLIENT ? "client" : "server",
                    UserdevRunConfig.empty());
            configureRunTask(task, kind, userdev, runDir, nativesDir, assetsDir,
                    versionMetadataFile, sourceRoots, minecraftVersion,
                    authenticated, credentialsFile, noMod);
            // No-mod variants intentionally skip the assemble dependency:
            // the consumer's JAR isn't on the classpath, so there's no
            // point building it. fetchAssets + extractNatives still
            // required — the game itself needs them.
            if (noMod) {
                task.dependsOn(fetchAssetsTask, extractNativesTask);
            } else {
                task.dependsOn(assembleTask, fetchAssetsTask, extractNativesTask);
            }
            if (kind == RunConfigSpec.Kind.CLIENT) {
                try {
                    task.dependsOn(project.getTasks().named(DISABLE_FORGE_EARLY_WINDOW_TASK));
                } catch (org.gradle.api.UnknownTaskException ignored) {
                }
            }
            if (activeLoader == LoaderProfile.NEOFORGE
                    || activeLoader == LoaderProfile.FORGE
                    || activeLoader == LoaderProfile.FABRIC) {
                boolean nfServer = (activeLoader == LoaderProfile.NEOFORGE
                        || activeLoader == LoaderProfile.FORGE)
                        && kind == RunConfigSpec.Kind.SERVER;
                if (nfServer) {
                    // Dedicated-server classpath is the parsed --installServer
                    // argfile classpath (loader + its libs); the client-stripped
                    // patched MC is resolved by FML via -DlibraryDirectory.
                    // resolveGameLibraries / runtimeClasspath are intentionally
                    // omitted — the argfile is self-contained, and they'd
                    // re-introduce client libs + the launcher dep.
                    TaskProvider<ParseServerArgsTask> parseServerTask = project.getTasks().named(
                            LoaderInstallConfigurator.PARSE_SERVER_ARGS_TASK,
                            ParseServerArgsTask.class);
                    Provider<List<File>> serverClasspath = parseServerTask
                            .flatMap(ParseServerArgsTask::getClasspathFile)
                            .map(rf -> {
                                try {
                                    return java.nio.file.Files.readAllLines(rf.getAsFile().toPath())
                                            .stream().map(File::new).filter(File::exists).toList();
                                } catch (java.io.IOException e) {
                                    throw new RuntimeException(
                                            "Could not read server launch-classpath manifest from "
                                                    + rf.getAsFile(), e);
                                }
                            });
                    task.classpath(project.files(serverClasspath));
                }
                if (!nfServer) {
                // Classpath = install's launch profile entries + Allay's
                // resolveGameLibraries output (vanilla Mojang libs the
                // installer doesn't fetch — lwjgl, log4j, joml, netty,
                // etc.) + libBundle deps + consumer source-set output.
                // Avoid Gradle's `runtimeClasspath` — it pulls in
                // CompilationConfigurator's launcher dep
                // (`net.neoforged:neoforge:V`), which trips FML's
                // joined-mode detection ("patched Minecraft jar is
                // missing"), and on Fabric it re-introduces the
                // raw libBundle JARs and makes Trove appear as a
                // peer mod in ModMenu instead of folded into the
                // consumer via fabric.classPathGroups.
                TaskProvider<ParseLaunchProfileTask> parseTask = project.getTasks().named(
                        LoaderInstallConfigurator.PARSE_LAUNCH_PROFILE_TASK,
                        ParseLaunchProfileTask.class);
                Provider<List<File>> launchClasspath = parseTask
                        .flatMap(ParseLaunchProfileTask::getClasspathFile)
                        .map(rf -> {
                            try {
                                return java.nio.file.Files.readAllLines(rf.getAsFile().toPath())
                                        .stream().map(File::new).filter(File::exists).toList();
                            } catch (java.io.IOException e) {
                                throw new RuntimeException(
                                        "Could not read launch-classpath manifest from "
                                                + rf.getAsFile(), e);
                            }
                        });
                task.classpath(project.files(launchClasspath));
                // Vanilla Mojang libs the loader's installer skips
                // — Allay's existing resolveGameLibraries task fetched
                // them and dropped them under the per-user game cache.
                TaskProvider<me.roundaround.allay.game.ResolveGameLibrariesTask> resolveLibsTask =
                        project.getRootProject().getTasks().named(
                                "resolveGameLibraries",
                                me.roundaround.allay.game.ResolveGameLibrariesTask.class);
                task.classpath(project.files(resolveLibsTask.map(t ->
                        t.getLibrariesDirectory().get().getAsFileTree()
                                .matching(s -> s.include("**/*.jar")))));
                // Fabric's installer does not download the Mojang MC jar
                // (no MC patching), so add the joined client+server JAR
                // explicitly. NeoForge / Forge get the patched MC via
                // their launch profile.
                //
                // Use the SAME stitch-merged jar Fabric compiles and
                // decompiles against (joined-fabric.jar, @Environment), not the
                // installertools merge (joined.jar, @OnlyIn) the NeoForge
                // baseline produces. The class sets are identical, but Fabric's
                // loader does side-stripping off @Environment and ignores
                // @OnlyIn — running against the @OnlyIn jar means no class on the
                // runtime classpath carries the annotations the loader expects,
                // diverging from what the consumer was compiled against. Keep all
                // three Fabric stages (compile / decompile / runtime) on one jar.
                if (activeLoader == LoaderProfile.FABRIC) {
                    me.roundaround.allay.game.GameCachePaths gamePaths = me.roundaround.allay.game.GameCachePaths.under(
                            project.getGradle().getGradleUserHomeDir().toPath().resolve("caches/allay/game"));
                    String mcVersion = properties.minecraftVersion.get();
                    String fabricProfile = LoaderProfile.FABRIC.decompileProfile().id();
                    File joinedFabricJar = gamePaths.joinedFabricJar(mcVersion).toFile();
                    File joinedLinemappedJar = gamePaths.joinedLinemappedJar(mcVersion, fabricProfile).toFile();
                    if (kind == RunConfigSpec.Kind.SERVER) {
                        // Dedicated server runs KnotServer against the raw
                        // (client-stripped) vanilla server jar, NOT the merged
                        // client+server jar the client run uses. It's already
                        // Mojang-mapped (no remap), so it runs directly — and
                        // running a client-stripped jar is what makes a
                        // server-only ClassNotFoundException (e.g.
                        // net.minecraft.client.KeyMapping from an unguarded
                        // client reference) actually surface in dev.
                        TaskProvider<me.roundaround.allay.game.FetchGameJarsTask> fetchGameJarsTask =
                                project.getRootProject().getTasks().named(
                                        "fetchGameJars",
                                        me.roundaround.allay.game.FetchGameJarsTask.class);
                        task.classpath(project.files(fetchGameJarsTask.flatMap(
                                me.roundaround.allay.game.FetchGameJarsTask::getServerJarFile)));
                    } else {
                        TaskProvider<me.roundaround.allay.game.MergeMinecraftJarsFabricTask> mergeJarsTask =
                                project.getRootProject().getTasks().named(
                                        "mergeMinecraftJarsFabric",
                                        me.roundaround.allay.game.MergeMinecraftJarsFabricTask.class);
                        task.classpath(project.files(me.roundaround.allay.game.GameJar.preferLinemapped(
                                project.getProviders(),
                                joinedFabricJar,
                                joinedLinemappedJar)).builtBy(mergeJarsTask));
                    }
                    // Add Gradle's runtimeClasspath for consumer-declared
                    // deps that aren't part of the loader's install
                    // (notably fabric-api, ModMenu, Cloth Config, etc.
                    // added on `implementation` by CompilationConfigurator
                    // when their property opt-ins are set).
                    //
                    // Drop two classes of entries:
                    //
                    // 1. Anything the production install dir already provides
                    //    (fabric-loader, sponge-mixin, intermediary, asm-9.x,
                    //    mixinextras — any of which can be pulled in
                    //    transitively by fabric-api / other consumer deps at a
                    //    possibly different version than the install dir's).
                    //    The install dir is authoritative; without dedup,
                    //    fabric-loader's startup tripwires fail with
                    //    "duplicate <library> classes found on classpath".
                    //
                    // 2. libBundle (Option B). libBundle is on
                    //    runtimeClasspath via its extendsFrom wiring, but under
                    //    uniform shaded staging the consumer mod — with the
                    //    bundled libraries shaded + RELOCATED inside — is
                    //    delivered as the shadowJar staged into <runDir>/mods/.
                    //    The raw, UNRELOCATED libBundle jars must therefore NOT
                    //    also ride the classpath: fabric-loader would discover
                    //    each one's fabric.mod.json as a peer mod AND apply its
                    //    (unrelocated) mixins a second time alongside the
                    //    relocated copy. Excluding them here is what the old
                    //    `-Dfabric.classPathGroups` grouping used to paper over
                    //    when the consumer ran loose/unrelocated.
                    //
                    // Match by *version-stripped artifact base name*, NOT by
                    // exact filename: the duplicate the install dir is meant
                    // to suppress is precisely the case where transitive
                    // resolution upgrades a loader-provided library to a
                    // different version (e.g. ModMenu drags in
                    // fabric-loader-0.19.2 while the install ships
                    // fabric-loader-0.18.5). Those differ only in the version
                    // segment, so an exact-filename match never catches them
                    // and both jars land on the classpath. The install dir
                    // holds only loader-internal singletons (fabric-loader,
                    // sponge-mixin, the asm-* family) and libBundle holds only
                    // the bundled libraries, so suppressing any runtime version
                    // of a base name either provides is both safe and exactly
                    // the intended behavior.
                    // CC-safe dedup: capturing a Configuration in the .map
                    // lambda below would fail config-cache serialization with
                    // "cannot serialize a lambda that captures or accepts a
                    // parameter of type org.gradle.api.artifacts.Configuration".
                    // Route both the install classpath and libBundle through
                    // their getElements()/Provider so the zipped functions only
                    // see CC-safe types (List<File>, Set<FileSystemLocation>).
                    Configuration runtimeClasspath =
                            project.getConfigurations().getByName("runtimeClasspath");
                    Configuration libBundleCfg =
                            project.getConfigurations().findByName("libBundle");
                    Provider<java.util.Set<FileSystemLocation>> libBundleElements =
                            libBundleCfg != null
                                    ? libBundleCfg.getElements()
                                    : project.provider(() -> java.util.Set.of());
                    Provider<java.util.Set<String>> excludedBaseNames = launchClasspath.zip(
                            libBundleElements,
                            (installFiles, libElems) -> {
                                java.util.Set<String> names = installFiles.stream()
                                        .map(f -> artifactBaseName(f.getName()))
                                        .collect(java.util.stream.Collectors.toCollection(
                                                java.util.HashSet::new));
                                libElems.forEach(loc ->
                                        names.add(artifactBaseName(loc.getAsFile().getName())));
                                return names;
                            });
                    Provider<List<File>> runtimeClasspathDedupedProvider = excludedBaseNames.zip(
                            runtimeClasspath.getElements(),
                            (excluded, runtimeElements) -> runtimeElements.stream()
                                    .map(FileSystemLocation::getAsFile)
                                    .filter(f -> !excluded.contains(artifactBaseName(f.getName())))
                                    // MC comes only from the jar chosen above; runtimeOnly's would put client classes on the server
                                    .filter(f -> !f.equals(joinedFabricJar) && !f.equals(joinedLinemappedJar))
                                    .toList());
                    task.classpath(project.files(runtimeClasspathDedupedProvider));
                }
                } // end !nfServer client/fabric classpath
                if (!noMod) {
                    // Option B: all three loaders
                    // deliver the consumer mod the same way — stage the built
                    // mod JAR into <runDir>/mods/, where each loader's
                    // production mods-folder locator discovers it (Forge +
                    // NeoForge ModsFolderLocator and fabric-loader's
                    // DirectoryModCandidateFinder all scan <gameDir>/mods in
                    // dev, with no dev-mode gate). This replaces the old
                    // asymmetry where Fabric/NeoForge ran loose, UNRELOCATED
                    // classes via `-Dfabric.classPathGroups` / `-Dfml.modFolders`
                    // while only Forge ran the real relocated jar — so every
                    // loader's dev run now exercises the same shading /
                    // relocation the shipped jar uses, and the trove-gametest
                    // harness resolves uniformly against the relocated bundle.
                    //
                    // When the consumer bundles libraries (libBundle non-empty)
                    // the staged jar is the relocated `shadowJar`; otherwise it
                    // is the plain `jar` (a non-bundling consumer has nothing to
                    // relocate, and shadowJar is disabled for it by
                    // LibraryBundleConfigurator). Either way the staged jar
                    // carries the loader manifest processResources produced, so
                    // the loader discovers it as the single consumer mod. The
                    // Fabric classpath block above drops libBundle so its raw,
                    // unrelocated jars don't ALSO get discovered as peer mods.
                    boolean bundling = LibraryBundleConfigurator.hasLibraryDeps(project);
                    // Capture only the archive Provider<File> + its CC-safe
                    // String archive components (resolved at task time), never the
                    // Task — the config cache rejects Task subtypes as serializable
                    // closure state. The version/classifier/extension pin down which
                    // OTHER jars in run/mods are prior versions of this one, so a
                    // version bump prunes its stale jar instead of booting both
                    // (see RunModsStaging).
                    TaskProvider<? extends org.gradle.api.tasks.bundling.AbstractArchiveTask> archiveTask =
                            bundling
                                    ? project.getTasks().named("shadowJar",
                                            com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar.class)
                                    : project.getTasks().named("jar",
                                            org.gradle.api.tasks.bundling.Jar.class);
                    task.dependsOn(archiveTask);
                    Provider<java.io.File> stagedModArchive = archiveTask
                            .flatMap(org.gradle.api.tasks.bundling.AbstractArchiveTask::getArchiveFile)
                            .map(rf -> rf.getAsFile());
                    Provider<String> stagedVersion = archiveTask
                            .flatMap(org.gradle.api.tasks.bundling.AbstractArchiveTask::getArchiveVersion)
                            .orElse("");
                    Provider<String> stagedClassifier = archiveTask
                            .flatMap(org.gradle.api.tasks.bundling.AbstractArchiveTask::getArchiveClassifier)
                            .orElse("");
                    Provider<String> stagedExtension = archiveTask
                            .flatMap(org.gradle.api.tasks.bundling.AbstractArchiveTask::getArchiveExtension)
                            .orElse("jar");
                    java.io.File modsDir = new java.io.File(runDir, "mods");
                    task.doFirst("stageConsumerModJar", t -> RunModsStaging.stage(
                            modsDir, stagedModArchive.get(), stagedVersion.get(),
                            stagedClassifier.get(), stagedExtension.get(), t.getLogger()));
                    // The game-test tasks stage a second, -gametest-classified
                    // jar into the same dir (GameTestConfigurator) and re-stage
                    // it on every test launch. A plain run must remove it, or
                    // the loader discovers the leftover test jar as a real mod
                    // and the game-test harness shows up in the mods list.
                    // An -Pallay.mcp run stages it instead (GameTestConfigurator).
                    if (!gameTestRun && !McpBridge.armsPlainRun(project, taskName)) {
                        task.doFirst("unstageGameTestModJar", t -> RunModsStaging.unstageGameTestSibling(
                                modsDir, stagedModArchive.get().getName(), stagedVersion.get(),
                                stagedClassifier.get(), stagedExtension.get(), t.getLogger()));
                    }
                } else {
                    // noMod: actively prune any consumer mod jar a prior
                    // run staged into run/mods, so "no mod" really means the
                    // loader discovers no consumer mod. Option B delivers the
                    // mod as a staged jar (not on the classpath), so skipping
                    // staging alone leaves a previous runClient's jar behind and
                    // it still loads. Read the archive's identity to know what to
                    // prune; do NOT depend on the archive task — noMod
                    // deliberately doesn't build the mod.
                    boolean bundling = LibraryBundleConfigurator.hasLibraryDeps(project);
                    TaskProvider<? extends org.gradle.api.tasks.bundling.AbstractArchiveTask> archiveTask =
                            bundling
                                    ? project.getTasks().named("shadowJar",
                                            com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar.class)
                                    : project.getTasks().named("jar",
                                            org.gradle.api.tasks.bundling.Jar.class);
                    Provider<String> stagedName = archiveTask
                            .flatMap(org.gradle.api.tasks.bundling.AbstractArchiveTask::getArchiveFileName);
                    Provider<String> stagedVersion = archiveTask
                            .flatMap(org.gradle.api.tasks.bundling.AbstractArchiveTask::getArchiveVersion)
                            .orElse("");
                    Provider<String> stagedClassifier = archiveTask
                            .flatMap(org.gradle.api.tasks.bundling.AbstractArchiveTask::getArchiveClassifier)
                            .orElse("");
                    Provider<String> stagedExtension = archiveTask
                            .flatMap(org.gradle.api.tasks.bundling.AbstractArchiveTask::getArchiveExtension)
                            .orElse("jar");
                    java.io.File modsDir = new java.io.File(runDir, "mods");
                    task.doFirst("unstageConsumerModJar", t -> RunModsStaging.unstage(
                            modsDir, stagedName.get(), stagedVersion.get(),
                            stagedClassifier.get(), stagedExtension.get(), "no-mod run", t.getLogger()));
                    task.doFirst("unstageGameTestModJar", t -> RunModsStaging.unstageGameTestSibling(
                            modsDir, stagedName.get(), stagedVersion.get(),
                            stagedClassifier.get(), stagedExtension.get(), t.getLogger()));
                    // Intentionally do NOT add libBundle to the classpath: in a
                    // real run the bundled libraries are relocated INSIDE the
                    // consumer jar, never standalone mods. Adding the raw libBundle
                    // would surface e.g. trove-fabric-core as its own Fabric mod
                    // (its fabric.mod.json gets discovered) — neither the consumer
                    // mod nor a clean no-mod env. Leave it off so no-mod is just
                    // loader + game + the consumer's own implementation deps.
                }
                return;
            }
            FileCollection runtimeClasspath = runtimeClasspathWithLoaderPatches(project);
            if (noMod) {
                // No-mod: classpath = loader / game / library deps
                // only. The consumer's source-set output (which contains
                // the compiled mod classes AND the FMJ / mods.toml the
                // loader auto-discovers) is deliberately omitted.
                task.classpath(runtimeClasspath);
            } else {
                task.classpath(
                        project.getExtensions().getByType(JavaPluginExtension.class)
                                .getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME).getOutput(),
                        runtimeClasspath);
            }
            augmentClasspathForLibraryMode(project, task);
        });
    }

    private static FileCollection runtimeClasspathWithLoaderPatches(Project project) {
        return project.getConfigurations().getByName("runtimeClasspath");
    }

    /**
     * Strip the trailing {@code -<version>} segment from a jar filename to
     * yield its artifact base name, e.g. {@code fabric-loader-0.18.5.jar}
     * and {@code fabric-loader-0.19.2.jar} both reduce to
     * {@code fabric-loader}. Used by the Fabric run-classpath dedup so a
     * loader-provided library is recognized as the same artifact even when
     * a transitive consumer dep upgraded it to a different version than the
     * production install dir ships.
     *
     * <p>The version boundary is the last {@code '-'} immediately followed
     * by a digit. Maven version strings (including Fabric's {@code +}-suffixed
     * forms like {@code 0.17.0+mixin.0.8.7}) always start with a digit, while
     * the artifact-id segments preceding them ({@code asm}, {@code sponge-mixin},
     * {@code asm-tree}) do not, so this cleanly separates id from version for
     * the loader-internal jars the install dir contains.
     */
    static String artifactBaseName(String fileName) {
        String name = fileName.endsWith(".jar")
                ? fileName.substring(0, fileName.length() - ".jar".length())
                : fileName;
        for (int i = name.length() - 2; i > 0; i--) {
            if (name.charAt(i) == '-' && Character.isDigit(name.charAt(i + 1))) {
                return name.substring(0, i);
            }
        }
        return name;
    }

    /**
     * Library-mode projects ({@code libraryMode()}) carry their
     * loader / userdev / game / mixin deps on {@code compileOnly} +
     * {@code testCompileOnly} + {@code testRuntimeOnly} instead of
     * {@code implementation} (see {@code CompilationConfigurator
     * .addLibraryAwareMainScopeDep}) so the published POM stays clean.
     * The side effect is that {@code runtimeClasspath} no longer carries
     * those deps, which would leave {@code runClient}/{@code runServer}
     * unable to launch.
     *
     * <p>To restore runnability for the library project itself, append
     * {@code compileClasspath} to the JavaExec classpath. {@code
     * compileClasspath} extends from {@code compileOnly} +
     * {@code implementation} + {@code api}, so it sees all of the
     * compile-only loader deps plus anything the library itself declared
     * on the standard main scopes. Duplicates with {@code runtimeClasspath}
     * are harmless — JavaExec's classpath FileCollection deduplicates.
     *
     * <p>This is gated on library mode so non-library consumer mods
     * keep the previously narrow {@code runtimeClasspath} composition.
     */
    private static void augmentClasspathForLibraryMode(Project project, JavaExec task) {
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);
        if (extension.isLibraryMode()) {
            task.classpath(project.getConfigurations().getByName("compileClasspath"));
        }
    }

    private void configureRunTask(
            JavaExec task,
            RunConfigSpec.Kind kind,
            UserdevRunConfig userdev,
            File runDir,
            File nativesDir,
            File assetsDir,
            File versionMetadataFile,
            FileCollection sourceRoots,
            String minecraftVersion,
            boolean authenticated,
            Path credentialsFile,
            boolean noMod) {
        task.setGroup(AllayTaskGroups.RUN);
        // Without this a fresh run dir has no eula.txt, and a dedicated server
        // refuses to boot with "Couldn't find Minecraft server thread" — the EULA
        // line scrolls past well above the stack trace.
        task.dependsOn("prepareDevWorld");
        String descriptionSuffix = (noMod ? " WITHOUT the consumer's mod loaded" : "")
                + (authenticated ? " using the cached Microsoft account (run :allayLogin once)"
                        : (noMod ? " — useful for A/B repros" : ""));
        task.setDescription("Launches the Minecraft "
                + (kind == RunConfigSpec.Kind.CLIENT ? "client" : "server")
                + " (" + activeLoader.id() + " loader)" + descriptionSuffix + ".");
        task.setWorkingDir(runDir);

        if (activeLoader == LoaderProfile.NEOFORGE
                || activeLoader == LoaderProfile.FORGE
                || activeLoader == LoaderProfile.FABRIC) {
            if ((activeLoader == LoaderProfile.NEOFORGE || activeLoader == LoaderProfile.FORGE)
                    && kind == RunConfigSpec.Kind.SERVER) {
                // NeoForge / Forge dedicated server runs off the separate
                // --installServer track (its own client-stripped patched MC +
                // launch argfile), not the client launch profile.
                configureFromServerProfile(task);
            } else {
                configureFromLaunchProfile(task, kind, runDir, nativesDir, assetsDir,
                        versionMetadataFile, authenticated, credentialsFile);
            }
            task.doFirst("createRunDir", t -> ensureExists(runDir));
            return;
        }

        String main = userdev.isPresent()
                ? userdev.mainClass()
                : (kind == RunConfigSpec.Kind.CLIENT ? activeLoader.clientMainClass() : activeLoader.serverMainClass());
        task.getMainClass().set(main);

        List<String> baseJvmArgs = new ArrayList<>();
        baseJvmArgs.add("-Xmx2G");
        baseJvmArgs.add(activeLoader.developmentJvmArg());
        baseJvmArgs.addAll(userdev.jvmArgs());
        task.jvmArgs(baseJvmArgs);
        task.getJvmArgumentProviders().add(new NativesPathArgs(nativesDir.toPath()));

        for (Map.Entry<String, String> e : userdev.systemProperties().entrySet()) {
            task.systemProperty(e.getKey(), e.getValue());
        }

        for (Map.Entry<String, String> e : userdev.environment().entrySet()) {
            String value = e.getValue();
            if (RunConfigTokens.containsToken(value)) {
                task.environment(e.getKey(), new EnvVarCallable(
                        value, sourceRoots, assetsDir, nativesDir, versionMetadataFile, minecraftVersion));
            } else {
                task.environment(e.getKey(), value);
            }
        }

        if (userdev.isPresent()) {
            // NeoForge / Forge: userdev's args list is the source of truth.
            // The authenticated path APPENDS the four auth args at the end
            // so they override whatever placeholder identity (if any) the
            // userdev list set earlier; CLI parsing in MC's main classes
            // takes the last-specified value for repeated flags.
            List<String> argTemplates = new ArrayList<>(userdev.args());
            if (kind == RunConfigSpec.Kind.SERVER) {
                argTemplates.add("--nogui");
            }
            // NeoForge's userdev `runs.client.args` deliberately omits
            // --username / --accessToken — Mojang's launcher injects them
            // at runtime, and ModDevGradle / FG6 append them at the build
            // side. Without them, MC's joptsimple parser fails with
            // "Missing required option(s) [accessToken]" before FML even
            // starts. Append placeholder identity here so a fresh checkout
            // launches without auth ceremony; the authenticated path below
            // overrides them via AuthenticatedRunArgsProvider when the
            // user has credentials cached.
            if (kind == RunConfigSpec.Kind.CLIENT && !authenticated) {
                argTemplates.add("--username");
                argTemplates.add("Player");
                argTemplates.add("--accessToken");
                argTemplates.add("0");
            }
            task.getArgumentProviders().add(new UserdevTokenArgsProvider(
                    argTemplates, versionMetadataFile, assetsDir, nativesDir,
                    sourceRoots, minecraftVersion));
            if (authenticated && kind == RunConfigSpec.Kind.CLIENT) {
                task.getArgumentProviders().add(new AuthenticatedRunArgsProvider(credentialsFile));
            }
        } else {
            String launchTarget = (kind == RunConfigSpec.Kind.CLIENT
                    ? activeLoader.clientLaunchTarget()
                    : activeLoader.serverLaunchTarget());
            if (launchTarget != null) {
                task.args("--launchTarget", launchTarget);
            }
            if (kind == RunConfigSpec.Kind.CLIENT) {
                // --assetIndex takes the asset INDEX ID (from
                // VersionMetadata.assetIndex.id, e.g. "30" for MC 26.1),
                // NOT the Minecraft version string. The two often differ:
                // a single asset index is shared across multiple MC
                // versions that touch the same asset set. Passing
                // minecraftVersion ("26.1") makes the game look for
                // assets/indexes/26.1.json which doesn't exist —
                // FetchAssetIndexTask writes the file named after
                // assetIndex.id (e.g. assets/indexes/30.json). Wrap the
                // arg in a provider so the version-metadata read defers
                // to task time (fetchVersionMetadata runs first via
                // fetchAssets transitive dep) and the resolved value
                // serializes cleanly into the configuration cache.
                task.args(
                        "--gameDir", runDir.getAbsolutePath(),
                        "--versionType", "release",
                        "--version", minecraftVersion);
                task.getArgumentProviders().add(new AssetIndexArg(versionMetadataFile));
                task.getArgumentProviders().add(new AssetsDirArg(assetsDir.toPath()));
                if (authenticated) {
                    // AuthenticatedRunArgsProvider emits --username + --uuid
                    // + --accessToken + --userType msa, refreshing the token
                    // chain at task-execution time.
                    task.getArgumentProviders().add(new AuthenticatedRunArgsProvider(credentialsFile));
                } else {
                    // Placeholder identity for the no-credentials path —
                    // game launches in "offline mode" (skins blank, realms
                    // unavailable, etc.) but the menu screens load.
                    task.args(
                            "--username", "Player",
                            "--accessToken", "0");
                }
            } else {
                task.args("--nogui");
            }
        }

        task.doFirst("createRunDir", t -> ensureExists(runDir));
    }

    /**
     * Configure a {@link JavaExec} run task from the production install's
     * launch profile. Reads mainClass + jvmArgs + gameArgs from the
     * parseLaunchProfile manifest, substitutes Mojang launcher
     * variables ({@code ${library_directory}}, {@code ${game_directory}},
     * {@code ${auth_*}}, etc.) at task execution time, and adds the
     * standard {@code -Xmx2G} JVM arg. Authenticated runs pass real
     * credentials in for the {@code ${auth_*}} variables; unauthenticated
     * runs use the placeholder identity.
     */
    private void configureFromLaunchProfile(
            JavaExec task,
            RunConfigSpec.Kind kind,
            File runDir,
            File nativesDir,
            File assetsDir,
            File versionMetadataFile,
            boolean authenticated,
            Path credentialsFile) {
        Project project = task.getProject();
        TaskProvider<ParseLaunchProfileTask> parseTask = project.getTasks().named(
                LoaderInstallConfigurator.PARSE_LAUNCH_PROFILE_TASK,
                ParseLaunchProfileTask.class);
        TaskProvider<InstallLoaderHeadlessTask> installTask = project.getTasks().named(
                LoaderInstallConfigurator.INSTALL_PRODUCTION_LOADER_CLIENT_TASK,
                InstallLoaderHeadlessTask.class);
        task.dependsOn(parseTask, installTask);

        // Compute install dir + profile id + manifest path from properties
        // directly. Cheaper + no Gradle "querying mapped value before task
        // completes" error than going through task-provider .get() chains
        // at config time.
        String loaderVersion = properties.resolvedLoaderVersion().get();
        String mcSegment = properties.minecraftVersion.get();
        String mcVersion = properties.minecraftVersion.get();
        Path installDir = LoaderInstallConfigurator.installCacheRoot(
                project.getGradle().getGradleUserHomeDir().toPath(),
                activeLoader.id(), loaderVersion, mcVersion);
        String profileId = LoaderInstallConfigurator.launchProfileId(
                activeLoader, loaderVersion, mcSegment, mcVersion);
        Path manifestFile = new File(project.getProjectDir(),
                ".gradle/allay/install/launch-profile.json").toPath();

        // Fabric's launch profile carries the client main class (KnotClient);
        // a dedicated server needs KnotServer. Every other case reads the
        // profile's own main class.
        boolean fabricServer = activeLoader == LoaderProfile.FABRIC
                && kind == RunConfigSpec.Kind.SERVER;
        if (fabricServer) {
            task.getMainClass().set(activeLoader.serverMainClass());
        } else {
            task.getMainClass().set(parseTask
                    .flatMap(ParseLaunchProfileTask::getManifestFile)
                    .map(rf -> readMainClass(rf.getAsFile().toPath())));
        }

        task.jvmArgs("-Xmx2G");
        if (activeLoader == LoaderProfile.FABRIC) {
            // -Dfabric.development=true flips fabric-loader into dev
            // mode (loose-classpath discovery, dev mappings,
            // intermediary fallback). The launch profile does not
            // carry this — Mojang's launcher doesn't need it.
            // NeoForge / Forge dev detection is heuristic-based and
            // works without an analogous JVM arg here today; keep
            // their path unchanged.
            task.jvmArgs(activeLoader.developmentJvmArg());
        }

        if (fabricServer) {
            // KnotServer needs none of the client profile's emulated-main JVM
            // arg or its client game args (--username/--assetIndex/... would
            // trip the dedicated-server arg parser). A bare `nogui` is all a
            // Fabric dev server takes; the game dir is the task's working dir.
            task.args("nogui");
        } else {
            LaunchProfileArgs.AuthIdentity authIdentity = LaunchProfileArgs.AuthIdentity.placeholder();

            task.getJvmArgumentProviders().add(LaunchProfileArgs.jvmArgs(
                    manifestFile, installDir, profileId,
                    runDir, nativesDir, assetsDir, versionMetadataFile, authIdentity));
            boolean useAuth = (kind == RunConfigSpec.Kind.CLIENT && authenticated);
            // For the authenticated path, drop the profile's own
            // --username/uuid/accessToken/userType pairs — AuthenticatedRunArgsProvider
            // emits the live-credential versions a few lines down, and MC's
            // joptsimple parser raises MultipleArgumentsForOptionException
            // (not a last-wins) on the duplicate --uuid.
            task.getArgumentProviders().add(useAuth
                    ? LaunchProfileArgs.gameArgsExcludingAuth(
                            manifestFile, installDir, profileId,
                            runDir, nativesDir, assetsDir, versionMetadataFile, authIdentity)
                    : LaunchProfileArgs.gameArgs(
                            manifestFile, installDir, profileId,
                            runDir, nativesDir, assetsDir, versionMetadataFile, authIdentity));

            if (useAuth) {
                task.getArgumentProviders().add(new AuthenticatedRunArgsProvider(credentialsFile));
            }
            if (kind == RunConfigSpec.Kind.SERVER) {
                task.args("--nogui");
            }
        }
    }

    /**
     * Configure a NeoForge / Forge {@code runServer} from the dedicated
     * server install ({@code --installServer}). Main class + jvm args +
     * program args come from the parsed launch argfile ({@code
     * ParseServerArgsTask}); the matching server classpath is set on the
     * task back in {@link #registerJavaExecTask}. The patched, client-stripped
     * server MC is found by FML through the argfile's absolute
     * {@code -DlibraryDirectory}, so a server-only client reference (e.g.
     * {@code net.minecraft.client.KeyMapping}) surfaces here exactly as it
     * would on a production server.
     */
    private void configureFromServerProfile(JavaExec task) {
        Project project = task.getProject();
        TaskProvider<ParseServerArgsTask> parseServerTask = project.getTasks().named(
                LoaderInstallConfigurator.PARSE_SERVER_ARGS_TASK, ParseServerArgsTask.class);
        TaskProvider<InstallLoaderHeadlessTask> installServerTask = project.getTasks().named(
                LoaderInstallConfigurator.INSTALL_PRODUCTION_LOADER_SERVER_TASK,
                InstallLoaderHeadlessTask.class);
        task.dependsOn(parseServerTask, installServerTask);

        // Fixed location parseServerArgs writes its manifest to. Computed
        // directly (not via the task-provider chain) to stay config-cache
        // friendly, mirroring configureFromLaunchProfile.
        Path manifestFile = new File(project.getProjectDir(),
                ".gradle/allay/install/server-launch-profile.json").toPath();

        task.getMainClass().set(parseServerTask
                .flatMap(ParseServerArgsTask::getManifestFile)
                .map(rf -> readMainClass(rf.getAsFile().toPath())));

        task.jvmArgs("-Xmx2G");
        // Argfile jvm args (module opens, absolute -DlibraryDirectory) and
        // program args (--fml.* version pins) pass through verbatim; `nogui`
        // makes it a headless dedicated server.
        task.getJvmArgumentProviders().add(LaunchProfileArgs.serverJvmArgs(manifestFile));
        task.getArgumentProviders().add(LaunchProfileArgs.serverGameArgs(manifestFile));
        task.args("nogui");
    }

    private static String readMainClass(Path manifestFile) {
        try {
            return me.roundaround.allay.install.LaunchProfileManifest.read(manifestFile).mainClass();
        } catch (java.io.IOException e) {
            throw new RuntimeException(
                    "Could not read mainClass from launch profile manifest at " + manifestFile, e);
        }
    }

    /**
     * Build the {@link RunConfigSpec} for one logical run. Mirrors the
     * argument set that {@link #configureRunTask} builds for the
     * non-authenticated JavaExec task — IDE configs and the JavaExec
     * must launch the same JVM. Authenticated specs are NOT built here;
     * they're emitted into the IDE as Gradle-task wrappers, not direct
     * Application configs (a follow-up handles that surface).
     */
    private RunConfigSpec buildSpec(
            Project project,
            RunConfigSpec.Kind kind,
            String taskName,
            String displayName,
            UserdevRunConfig userdev,
            File runDir,
            String minecraftVersion) {
        String mainClass = userdev.isPresent()
                ? userdev.mainClass()
                : (kind == RunConfigSpec.Kind.CLIENT ? activeLoader.clientMainClass() : activeLoader.serverMainClass());

        List<String> jvmArgs = new ArrayList<>();
        jvmArgs.add("-Xmx2G");
        jvmArgs.add(activeLoader.developmentJvmArg());
        // The natives path is a literal under {@code gradleUserHome};
        // bake it into the IDE config rather than a token.
        jvmArgs.add("-Djava.library.path=" + new File(project.getGradle().getGradleUserHomeDir(),
                "caches/allay/game/natives/" + minecraftVersion + "/"
                        + RuleEvaluator.OsInfo.current().name()).getAbsolutePath());

        // userdev jvmArgs may carry tokens (rare in practice — NeoForge
        // ships literal --enable-native-access etc.); pass them through
        // the template channel so generateRunConfigs substitutes
        // consistently.
        List<String> jvmArgTemplates = new ArrayList<>(userdev.jvmArgs());

        Map<String, String> systemProperties = new LinkedHashMap<>(userdev.systemProperties());

        Map<String, String> envTemplates = new LinkedHashMap<>(userdev.environment());

        List<String> programArgTemplates = new ArrayList<>();
        if (userdev.isPresent()) {
            programArgTemplates.addAll(userdev.args());
            if (kind == RunConfigSpec.Kind.SERVER) {
                programArgTemplates.add("--nogui");
            }
            // Mirror configureRunTask: NeoForge userdev omits --username /
            // --accessToken, MC requires them. Generated IDE configs need
            // them too so launching from IntelliJ/Eclipse/VS Code matches
            // the JavaExec path.
            if (kind == RunConfigSpec.Kind.CLIENT) {
                programArgTemplates.add("--username");
                programArgTemplates.add("Player");
                programArgTemplates.add("--accessToken");
                programArgTemplates.add("0");
            }
        } else {
            String launchTarget = (kind == RunConfigSpec.Kind.CLIENT
                    ? activeLoader.clientLaunchTarget()
                    : activeLoader.serverLaunchTarget());
            if (launchTarget != null) {
                programArgTemplates.add("--launchTarget");
                programArgTemplates.add(launchTarget);
            }
            if (kind == RunConfigSpec.Kind.CLIENT) {
                programArgTemplates.add("--gameDir");
                programArgTemplates.add(runDir.getAbsolutePath());
                programArgTemplates.add("--assetIndex");
                // {asset_index} token resolves at GenerateRunConfigsTask time
                // to VersionMetadata.assetIndex.id (e.g. "30" for MC 26.1) —
                // see configureRunTask's matching JavaExec path. Passing
                // minecraftVersion directly would make IDE configs ship the
                // wrong --assetIndex and the launched game would fail with
                // "Can't open the resource index file" → broken panorama,
                // missing icon, missing sound events.
                programArgTemplates.add("{asset_index}");
                programArgTemplates.add("--username");
                programArgTemplates.add("Player");
                programArgTemplates.add("--accessToken");
                programArgTemplates.add("0");
                programArgTemplates.add("--versionType");
                programArgTemplates.add("release");
                programArgTemplates.add("--version");
                programArgTemplates.add(minecraftVersion);
                programArgTemplates.add("--assetsDir");
                programArgTemplates.add("{assets_root}");
            } else {
                programArgTemplates.add("--nogui");
            }
        }

        return new RunConfigSpec(
                taskName,
                displayName,
                "Launches the Minecraft " + (kind == RunConfigSpec.Kind.CLIENT ? "client" : "server")
                        + " (" + activeLoader.id() + " loader).",
                kind,
                mainClass,
                runDir,
                jvmArgs,
                jvmArgTemplates,
                systemProperties,
                envTemplates,
                programArgTemplates,
                "runtimeClasspath",
                ideaModuleName(project),
                project.getName(),
                RunConfigSpec.LaunchStyle.APPLICATION,
                project.getPath());
    }

    /**
     * Build the spec for the authenticated client sibling, marked
     * {@link RunConfigSpec.LaunchStyle#GRADLE_TASK} so the IDE
     * writers emit a Gradle-task wrapper (IntelliJ
     * {@code GradleRunConfiguration}, Eclipse Buildship launch).
     * Most spec fields are unused in that mode — the Gradle task
     * itself owns main class, classpath, JVM args. We still set
     * sensible values so a future writer that wants to fall back to
     * an Application-style emission has data to work with.
     */
    private RunConfigSpec buildAuthenticatedSpec(
            Project project, String taskName, String displayName) {
        return new RunConfigSpec(
                taskName,
                displayName,
                "Launches the Minecraft client (" + activeLoader.id()
                        + " loader) using the cached Microsoft account; run :allayLogin once.",
                RunConfigSpec.Kind.CLIENT,
                activeLoader.clientMainClass(),
                new File(project.getProjectDir(), "run"),
                List.of(),
                List.of(),
                Map.of(),
                Map.of(),
                List.of(),
                "runtimeClasspath",
                ideaModuleName(project),
                project.getName(),
                RunConfigSpec.LaunchStyle.GRADLE_TASK,
                project.getPath());
    }

    /**
     * Build the spec for one of the {@code run{Client,Server}NoMod}
     * siblings, marked
     * {@link RunConfigSpec.LaunchStyle#GRADLE_TASK} so the IDE writers
     * emit a Gradle-task wrapper. The Gradle task's {@code noMod=true}
     * branch in {@link #registerJavaExecTask} already omits the
     * consumer source-set output + libBundle from the launch classpath;
     * delegating IDE launches to that task is the cleanest way to keep
     * the IDE-side classpath in sync. (An Application-style IDE config
     * would have the IDE rebuild classpath from the module's
     * mainSourceSet at launch time and re-introduce the mod.)
     */
    private RunConfigSpec buildNoModSpec(
            Project project, RunConfigSpec.Kind kind, String taskName, String displayName) {
        String mainClass = kind == RunConfigSpec.Kind.CLIENT
                ? activeLoader.clientMainClass()
                : activeLoader.serverMainClass();
        return new RunConfigSpec(
                taskName,
                displayName,
                "Launches the Minecraft "
                        + (kind == RunConfigSpec.Kind.CLIENT ? "client" : "server")
                        + " (" + activeLoader.id()
                        + " loader) WITHOUT the consumer's mod loaded — useful for A/B repros.",
                kind,
                mainClass,
                new File(project.getProjectDir(), "run"),
                List.of(),
                List.of(),
                Map.of(),
                Map.of(),
                List.of(),
                "runtimeClasspath",
                ideaModuleName(project),
                project.getName(),
                RunConfigSpec.LaunchStyle.GRADLE_TASK,
                project.getPath());
    }

    /**
     * Build the spec for {@code runClientNoModAuthenticated} — the no-mod +
     * authenticated client sibling. {@link RunConfigSpec.LaunchStyle#GRADLE_TASK}
     * for the same reason as {@link #buildNoModSpec} (the {@code noMod=true}
     * branch's run/mods prune + classpath shaping live in the Gradle task) and
     * {@link #buildAuthenticatedSpec} (credentials resolve at task time).
     */
    private RunConfigSpec buildNoModAuthenticatedSpec(
            Project project, String taskName, String displayName) {
        return new RunConfigSpec(
                taskName,
                displayName,
                "Launches the Minecraft client (" + activeLoader.id()
                        + " loader) WITHOUT the consumer's mod, using the cached Microsoft "
                        + "account; run :allayLogin once.",
                RunConfigSpec.Kind.CLIENT,
                activeLoader.clientMainClass(),
                new File(project.getProjectDir(), "run"),
                List.of(),
                List.of(),
                Map.of(),
                Map.of(),
                List.of(),
                "runtimeClasspath",
                ideaModuleName(project),
                project.getName(),
                RunConfigSpec.LaunchStyle.GRADLE_TASK,
                project.getPath());
    }

    private static String ideaModuleName(Project project) {
        // IntelliJ derives module names from the Gradle project path.
        // Single-project builds get the rootProject name's `.main`
        // submodule; subprojects get `{root}.{path...}.main`. The
        // generated XML's <module name="..."/> matches IntelliJ's
        // imported module name precisely.
        if (project == project.getRootProject()) {
            return project.getRootProject().getName() + ".main";
        }
        // Replace ':' with '.' and strip the leading colon.
        String path = project.getPath().substring(1).replace(':', '.');
        return project.getRootProject().getName() + "." + path + ".main";
    }

    /**
     * Resolve the active loader's userdev JAR (NeoForge / Forge only),
     * read its {@code runs} block, and return one
     * {@link UserdevRunConfig} per declared run type. Empty map on
     * unsupported loader, missing artifact, or any parse error — caller
     * code falls back to {@link LoaderProfile} defaults. Same detached-
     * configuration shape as {@code CompilationConfigurator
     * .addNeoForgeForgeUserdevLibraries}; redundant resolution is
     * acceptable because the resolved JAR is cached at the Gradle level.
     */
    private Map<String, UserdevRunConfig> resolveUserdevRuns(Project project) {
        if (activeLoader != LoaderProfile.NEOFORGE && activeLoader != LoaderProfile.FORGE) {
            return Map.of();
        }
        DependencyHandler dependencies = project.getDependencies();
        // Sentinel resolution; see AllayProperties#resolvedLoaderVersion.
        String coord = activeLoader.launcherCoordinate(
                properties.resolvedLoaderVersion().get(), properties.minecraftVersion.get()) + ":userdev@jar";

        Configuration userdevResolver = project.getConfigurations()
                .detachedConfiguration(dependencies.create(coord));
        userdevResolver.setTransitive(false);

        Provider<Map<String, UserdevRunConfig>> runs = project.getProviders().of(
                LoaderUserdevRunsValueSource.class, spec ->
                        spec.parameters(p -> p.getUserdevJar().fileProvider(
                                project.provider(() -> {
                                    try {
                                        Set<File> files = userdevResolver.getFiles();
                                        return files.isEmpty() ? null : files.iterator().next();
                                    } catch (RuntimeException e) {
                                        return null;
                                    }
                                }))));
        return runs.get();
    }

    private static void ensureExists(File dir) {
        if (!dir.exists() && !dir.mkdirs()) {
            throw new RuntimeException("Could not create run directory: " + dir);
        }
    }

    /**
     * Native library path for the JVM. Wrapped as a named class rather
     * than a lambda so it serializes cleanly into the configuration cache.
     */
    private static final class NativesPathArgs implements CommandLineArgumentProvider, Serializable {
        private final Path nativesDir;

        NativesPathArgs(Path nativesDir) {
            this.nativesDir = nativesDir;
        }

        @Override
        public Iterable<String> asArguments() {
            return List.of("-Djava.library.path=" + nativesDir.toAbsolutePath());
        }
    }

    /**
     * The {@code --assetsDir} arg is wrapped in a provider so the absolute
     * path serializes cleanly into the configuration cache (rather than
     * being captured eagerly at config time). Fallback path only — when
     * userdev is present, {@code --assetsDir} comes from the userdev args
     * list with a {@code {assets_root}} token instead.
     */
    private static final class AssetsDirArg implements CommandLineArgumentProvider, Serializable {
        private final Path assetsDir;

        AssetsDirArg(Path assetsDir) {
            this.assetsDir = assetsDir;
        }

        @Override
        public Iterable<String> asArguments() {
            return List.of("--assetsDir", assetsDir.toAbsolutePath().toString());
        }
    }

    /**
     * The {@code --assetIndex} arg is wrapped in a provider so the asset
     * index ID is read from the version metadata file at task time, AFTER
     * fetchVersionMetadata (a transitive dep via fetchAssets →
     * fetchAssetIndex → fetchVersionMetadata) has written it. The asset
     * index ID is taken from {@link VersionMetadata#assetIndex()}'s
     * {@code id} field (e.g. {@code "30"} for MC 26.1), not the Minecraft
     * version string — passing the MC version makes the game look for
     * {@code assets/indexes/{mcVersion}.json} which doesn't exist, since
     * FetchAssetIndexTask writes the file under
     * {@code assets/indexes/{assetIndexId}.json}. The mismatch surfaces at
     * runtime as "Can't open the resource index file" + every asset-index-
     * resolved resource missing (panorama, mod icon, sounds, lang).
     */
    private static final class AssetIndexArg implements CommandLineArgumentProvider, Serializable {
        private final File versionMetadataFile;

        AssetIndexArg(File versionMetadataFile) {
            this.versionMetadataFile = versionMetadataFile;
        }

        @Override
        public Iterable<String> asArguments() {
            return List.of("--assetIndex", RunConfigTokens.readAssetIndexId(versionMetadataFile));
        }
    }

    /**
     * Resolves {@code {token}} placeholders in a list of program-arg
     * templates pulled from the userdev {@code runs.{type}.args} block.
     * Captures only CC-safe state ({@link FileCollection}, {@link File},
     * {@link String}) so it serializes cleanly into the configuration
     * cache; the actual token substitution happens on each task
     * invocation in {@link #asArguments()}.
     */
    private static final class UserdevTokenArgsProvider
            implements CommandLineArgumentProvider, Serializable {
        private final List<String> templates;
        private final File versionMetadataFile;
        private final File assetsDir;
        private final File nativesDir;
        private final FileCollection sourceRoots;
        private final String minecraftVersion;

        UserdevTokenArgsProvider(
                List<String> templates,
                File versionMetadataFile,
                File assetsDir,
                File nativesDir,
                FileCollection sourceRoots,
                String minecraftVersion) {
            this.templates = List.copyOf(templates);
            this.versionMetadataFile = versionMetadataFile;
            this.assetsDir = assetsDir;
            this.nativesDir = nativesDir;
            this.sourceRoots = sourceRoots;
            this.minecraftVersion = minecraftVersion;
        }

        @Override
        public Iterable<String> asArguments() {
            List<String> resolved = new ArrayList<>(templates.size());
            for (String template : templates) {
                resolved.add(RunConfigTokens.substitute(
                        template, sourceRoots, assetsDir, nativesDir,
                        versionMetadataFile, minecraftVersion));
            }
            return resolved;
        }
    }

    /**
     * {@link Callable} body for environment-var values containing token
     * placeholders (the only one in practice being NeoForge's
     * {@code MOD_CLASSES = {source_roots}}). JavaExec resolves Callable
     * env values at task-execution time, which is exactly when source-set
     * output dirs are populated.
     */
    private static final class EnvVarCallable implements Callable<String>, Serializable {
        private final String template;
        private final FileCollection sourceRoots;
        private final File assetsDir;
        private final File nativesDir;
        private final File versionMetadataFile;
        private final String minecraftVersion;

        EnvVarCallable(String template, FileCollection sourceRoots, File assetsDir,
                       File nativesDir, File versionMetadataFile, String minecraftVersion) {
            this.template = template;
            this.sourceRoots = sourceRoots;
            this.assetsDir = assetsDir;
            this.nativesDir = nativesDir;
            this.versionMetadataFile = versionMetadataFile;
            this.minecraftVersion = minecraftVersion;
        }

        @Override
        public String call() {
            return RunConfigTokens.substitute(template, sourceRoots, assetsDir, nativesDir,
                    versionMetadataFile, minecraftVersion);
        }

        /**
         * Gradle's {@code ProcessForkOptions.environment(name, value)} stores
         * the value as an {@code Object} and converts to {@code String} via
         * {@code String.valueOf(value)} at fork time, which delegates to
         * {@link Object#toString()}. It does NOT special-case
         * {@link Callable} — relying on Gradle to {@code .call()} the value
         * leaks the Callable's identity-string (e.g. "EnvVarCallable@5ece8137")
         * into the child JVM's environment, which downstream loaders then
         * treat as a literal path. NeoForge's {@code InDevFolderLocator}
         * fails with "File EnvVarCallable@... is not a jar file" when this
         * happens. Overriding {@code toString()} to invoke {@code call()}
         * makes {@code String.valueOf} produce the resolved template at fork
         * time — by then {@code FileCollection.getFiles()} sees populated
         * source-set output dirs.
         */
        @Override
        public String toString() {
            return call();
        }
    }

}
