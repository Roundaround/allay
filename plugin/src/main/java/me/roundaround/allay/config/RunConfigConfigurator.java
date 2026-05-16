package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.RuleEvaluator;
import me.roundaround.allay.properties.LoaderUserdevRunsValueSource;
import me.roundaround.allay.runs.GenerateRunConfigsTask;
import me.roundaround.allay.runs.IdeRunConfigWriter;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.runs.RunConfigSpec;
import me.roundaround.allay.runs.RunConfigTokens;
import me.roundaround.allay.runs.UserdevRunConfig;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.file.FileCollection;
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
 * (when {@code dev_login_version} is set on a Fabric/Quilt loader)
 * {@code clientWithDevLogin} {@link JavaExec} tasks, plus the
 * {@link GenerateRunConfigsTask generateRunConfigs} task that emits
 * IntelliJ / Eclipse / VS Code run-config files for every registered
 * run (SPEC §5.16, §5.12).
 *
 * <p>Both task families are driven from the same list of
 * {@link RunConfigSpec} instances built once at apply time. The IDE
 * writers materialize {@code {token}} placeholders at
 * {@code generateRunConfigs}'s own task-execution time; the
 * {@link JavaExec} tasks substitute at their task-execution time via
 * {@link UserdevTokenArgsProvider} + {@link EnvVarCallable} so the
 * configuration cache stores only unresolved templates either way.
 *
 * <p>For Fabric and Quilt, the layout is the simple "main class is the
 * launcher" form — {@link LoaderProfile#clientMainClass()} drives
 * {@code mainClass}, the legacy hand-rolled program-args set
 * ({@code --gameDir}, {@code --assetIndex}, {@code --version}, …) goes on
 * the args list, and the dev marker flows through a JVM arg.
 *
 * <p>For NeoForge and Forge, the userdev artifact's {@code config.json}
 * carries a {@code runs.{client,server}} block with the loader's actual
 * startup contract: main class, JVM args (e.g.
 * {@code --enable-native-access=ALL-UNNAMED}, {@code --add-opens}…),
 * system properties ({@code java.net.preferIPv6Addresses}), templated
 * program args ({@code --assetIndex {asset_index}}), and an environment-
 * variable map ({@code MOD_CLASSES = {source_roots}}). The block is
 * surfaced via {@link LoaderUserdevRunsValueSource}; when it parses
 * cleanly, every one of those fields wins over the
 * {@link LoaderProfile} fallback. When it doesn't (functional tests
 * without a real userdev JAR, network-offline builds), the
 * {@link LoaderProfile} defaults still produce a valid task wiring —
 * just one that won't actually launch a real game without the userdev
 * args.
 *
 * <p>Per-variant siblings (`client-{variant}`, `server-{variant}`) are
 * intentionally not emitted: the variants feature is being retired in
 * favor of a multi-subproject + build-services layout
 * (MANUAL_ISSUES_AND_TASKS.md). Once that lands, per-variant runs are
 * just the loader-subproject's own {@code runClient}.
 */
public final class RunConfigConfigurator implements Configurator {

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

        TaskProvider<Task> assembleTask = project.getTasks().named("assemble");
        // fetchAssets / extractNatives are hoisted to the root project (see
        // GameArtifactConfigurator's "Multi-subproject hoisting" javadoc), so
        // look them up there rather than on the current project — in a
        // single-project build rootProject == project so the lookup still
        // works either way.
        TaskProvider<Task> fetchAssetsTask = project.getRootProject().getTasks().named("fetchAssets");
        TaskProvider<Task> extractNativesTask = project.getRootProject().getTasks().named("extractNatives");
        TaskProvider<Task> fetchVersionMetadataTask =
                project.getRootProject().getTasks().named("fetchVersionMetadata");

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

        // Build the spec list once — it's shared between the JavaExec
        // tasks below and generateRunConfigs.
        Provider<List<RunConfigSpec>> specsProvider = project.provider(() -> {
            Map<String, UserdevRunConfig> userdev = runsProvider.get();
            UserdevRunConfig client = userdev.getOrDefault("client", UserdevRunConfig.empty());
            UserdevRunConfig server = userdev.getOrDefault("server", UserdevRunConfig.empty());

            List<RunConfigSpec> specs = new ArrayList<>(3);
            specs.add(buildSpec(project, RunConfigSpec.Kind.CLIENT, "runClient",
                    "client", client, runDir, version, /*addDevLoginArg*/ false));
            specs.add(buildSpec(project, RunConfigSpec.Kind.SERVER, "runServer",
                    "server", server, runDir, version, false));
            if (shouldRegisterDevLogin()) {
                // Inherit the client config; --msa is the DevLogin flag that forces
                // the Microsoft sign-in flow (matches roundalib-gradle's predecessor).
                specs.add(buildSpec(project, RunConfigSpec.Kind.CLIENT, "clientWithDevLogin",
                        "clientWithDevLogin", client, runDir, version, /*addDevLoginArg*/ true));
            }
            return specs;
        });

        registerJavaExecTask(project, "runClient", RunConfigSpec.Kind.CLIENT,
                runsProvider, runDir, nativesDir, assetsDir, versionMetadataFile,
                sourceRoots, version, assembleTask, fetchAssetsTask, extractNativesTask,
                /*addDevLoginArg*/ false);

        registerJavaExecTask(project, "runServer", RunConfigSpec.Kind.SERVER,
                runsProvider, runDir, nativesDir, assetsDir, versionMetadataFile,
                sourceRoots, version, assembleTask, fetchAssetsTask, extractNativesTask,
                false);

        if (shouldRegisterDevLogin()) {
            registerJavaExecTask(project, "clientWithDevLogin", RunConfigSpec.Kind.CLIENT,
                    runsProvider, runDir, nativesDir, assetsDir, versionMetadataFile,
                    sourceRoots, version, assembleTask, fetchAssetsTask, extractNativesTask,
                    /*addDevLoginArg*/ true);
        }

        project.getTasks().register("generateRunConfigs", GenerateRunConfigsTask.class, task -> {
            task.setGroup("Allay");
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

    private boolean shouldRegisterDevLogin() {
        return properties.devLoginVersion.isPresent()
                && activeLoader.fabricCompatibleAddons();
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
            boolean addDevLoginArg) {
        project.getTasks().register(taskName, JavaExec.class, task -> {
            UserdevRunConfig userdev = runsProvider.get().getOrDefault(
                    kind == RunConfigSpec.Kind.CLIENT ? "client" : "server",
                    UserdevRunConfig.empty());
            configureRunTask(task, kind, userdev, runDir, nativesDir, assetsDir,
                    versionMetadataFile, sourceRoots, minecraftVersion, addDevLoginArg);
            task.dependsOn(assembleTask, fetchAssetsTask, extractNativesTask);
            task.classpath(
                    project.getExtensions().getByType(JavaPluginExtension.class)
                            .getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME).getOutput(),
                    project.getConfigurations().getByName("runtimeClasspath"));
            augmentClasspathForLibraryMode(project, task);
        });
    }

    /**
     * Library-mode projects ({@code configureForLibrary()}) carry their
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
        if (extension.isConfiguredForLibrary()) {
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
            boolean addDevLoginArg) {
        task.setGroup("Allay");
        String descriptionSuffix = addDevLoginArg ? " using DevLogin (--msa)" : "";
        task.setDescription("Launches the Minecraft "
                + (kind == RunConfigSpec.Kind.CLIENT ? "client" : "server")
                + " (" + activeLoader.id() + " loader)" + descriptionSuffix + ".");
        task.setWorkingDir(runDir);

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
            List<String> argTemplates = new ArrayList<>(userdev.args());
            if (kind == RunConfigSpec.Kind.SERVER) {
                argTemplates.add("--nogui");
            }
            if (addDevLoginArg) {
                argTemplates.add("--msa");
            }
            task.getArgumentProviders().add(new UserdevTokenArgsProvider(
                    argTemplates, versionMetadataFile, assetsDir, nativesDir,
                    sourceRoots, minecraftVersion));
        } else {
            String launchTarget = (kind == RunConfigSpec.Kind.CLIENT
                    ? activeLoader.clientLaunchTarget()
                    : activeLoader.serverLaunchTarget());
            if (launchTarget != null) {
                task.args("--launchTarget", launchTarget);
            }
            if (kind == RunConfigSpec.Kind.CLIENT) {
                task.args(
                        "--gameDir", runDir.getAbsolutePath(),
                        "--assetIndex", minecraftVersion,
                        "--username", "Player",
                        "--accessToken", "0",
                        "--versionType", "release",
                        "--version", minecraftVersion);
                task.getArgumentProviders().add(new AssetsDirArg(assetsDir.toPath()));
                if (addDevLoginArg) {
                    task.args("--msa");
                }
            } else {
                task.args("--nogui");
            }
        }

        task.doFirst("createRunDir", t -> ensureExists(runDir));
    }

    /**
     * Build the {@link RunConfigSpec} for one logical run. Mirrors the
     * argument set that {@link #configureRunTask} builds for the
     * {@code JavaExec} task — IDE configs and the JavaExec must launch
     * the same JVM.
     */
    private RunConfigSpec buildSpec(
            Project project,
            RunConfigSpec.Kind kind,
            String taskName,
            String displayName,
            UserdevRunConfig userdev,
            File runDir,
            String minecraftVersion,
            boolean addDevLoginArg) {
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
            if (addDevLoginArg) {
                programArgTemplates.add("--msa");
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
                programArgTemplates.add(minecraftVersion);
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
                if (addDevLoginArg) {
                    programArgTemplates.add("--msa");
                }
            } else {
                programArgTemplates.add("--nogui");
            }
        }

        return new RunConfigSpec(
                taskName,
                displayName,
                "Launches the Minecraft " + (kind == RunConfigSpec.Kind.CLIENT ? "client" : "server")
                        + " (" + activeLoader.id() + " loader)"
                        + (addDevLoginArg ? " using DevLogin (--msa)" : "") + ".",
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
                project.getName());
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
        String coord = activeLoader.launcherCoordinate(
                properties.loaderVersion.get(), properties.minecraftVersion.get()) + ":userdev@jar";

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
    }

}
