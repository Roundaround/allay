package me.roundaround.allay.config;

import com.google.gson.Gson;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.RuleEvaluator;
import me.roundaround.allay.game.VersionMetadata;
import me.roundaround.allay.properties.LoaderUserdevRunsValueSource;
import me.roundaround.allay.runs.LoaderProfile;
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
import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Registers the canonical {@code runClient} / {@code runServer}
 * {@link JavaExec} tasks for the configured loader (SPEC §5.16).
 *
 * <p>For Fabric and Quilt, the layout is the simple "main class is the
 * launcher" form — {@link LoaderProfile#clientMainClass()} drives
 * {@code mainClass}, the legacy hand-rolled program-args set
 * ({@code --gameDir}, {@code --assetIndex}, {@code --version}, …) goes on
 * the JavaExec args list, and the dev marker flows through a JVM arg.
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
 * <p>Token substitution ({@code {asset_index}}, {@code {assets_root}},
 * {@code {source_roots}}, {@code {natives}}, {@code {mc_version}}) runs
 * at task-execution time inside {@link UserdevTokenArgsProvider} and
 * {@link EnvVarCallable}, so the configuration cache stores the
 * unresolved templates and the resolved strings are recomputed on each
 * task invocation. Build-context inputs (assets dir, natives dir, source
 * set output) are captured as CC-safe {@link File} / {@link FileCollection}
 * references on the provider; the per-task ProviderFactory wiring is
 * deliberately avoided so the providers serialize as plain field state.
 *
 * <p>IDE-specific writers (IntelliJ XML, Eclipse {@code .launch}, VS Code
 * {@code launch.json}) and the per-variant + DevLogin sibling configs
 * are deferred to follow-ups; the {@link JavaExec} form is the canonical
 * one and is always present so {@code ./gradlew runClient} works in any
 * environment regardless of IDE detection.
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
        // can't resolve userdev at plugin-apply time (this method) — the
        // detached configuration would silently fail and the run-config
        // fallback path would kick in for every NeoForge / Forge consumer.
        // Cache the lookup behind a Provider so it materializes lazily;
        // each task's register-configure action calls runsProvider.get()
        // and gets the resolved Map post-afterEvaluate.
        Provider<Map<String, UserdevRunConfig>> runsProvider =
                project.provider(() -> resolveUserdevRuns(project));

        project.getTasks().register("runClient", JavaExec.class, task -> {
            UserdevRunConfig clientRun = runsProvider.get()
                    .getOrDefault("client", UserdevRunConfig.empty());
            configureRunTask(task, RunKind.CLIENT, clientRun, runDir,
                    nativesDir, assetsDir, versionMetadataFile, sourceRoots, version);
            task.dependsOn(assembleTask, fetchAssetsTask, extractNativesTask);
            task.classpath(
                    mainOutput,
                    project.getConfigurations().getByName("runtimeClasspath"));
            augmentClasspathForLibraryMode(project, task);
        });

        project.getTasks().register("runServer", JavaExec.class, task -> {
            UserdevRunConfig serverRun = runsProvider.get()
                    .getOrDefault("server", UserdevRunConfig.empty());
            configureRunTask(task, RunKind.SERVER, serverRun, runDir,
                    nativesDir, assetsDir, versionMetadataFile, sourceRoots, version);
            task.dependsOn(assembleTask, fetchAssetsTask, extractNativesTask);
            task.classpath(
                    mainOutput,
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

    private enum RunKind {CLIENT, SERVER}

    private void configureRunTask(
            JavaExec task,
            RunKind kind,
            UserdevRunConfig userdev,
            File runDir,
            File nativesDir,
            File assetsDir,
            File versionMetadataFile,
            FileCollection sourceRoots,
            String minecraftVersion) {
        task.setGroup("Allay");
        task.setDescription("Launches the Minecraft "
                + (kind == RunKind.CLIENT ? "client" : "server")
                + " (" + activeLoader.id() + " loader).");
        task.setWorkingDir(runDir);

        // mainClass: userdev wins; otherwise LoaderProfile's per-loader fallback.
        String main = userdev.isPresent()
                ? userdev.mainClass()
                : (kind == RunKind.CLIENT ? activeLoader.clientMainClass() : activeLoader.serverMainClass());
        task.getMainClass().set(main);

        // JVM args: -Xmx + dev marker stay on every run config; userdev's
        // jvmArgs append after.
        List<String> baseJvmArgs = new ArrayList<>();
        baseJvmArgs.add("-Xmx2G");
        baseJvmArgs.add(activeLoader.developmentJvmArg());
        baseJvmArgs.addAll(userdev.jvmArgs());
        task.jvmArgs(baseJvmArgs);
        task.getJvmArgumentProviders().add(new NativesPathArgs(nativesDir.toPath()));

        // System properties from userdev (no token substitution observed in
        // practice — NeoForge ships literal values).
        for (Map.Entry<String, String> e : userdev.systemProperties().entrySet()) {
            task.systemProperty(e.getKey(), e.getValue());
        }

        // Environment vars from userdev. Token substitution at task-execution
        // time so {source_roots} resolves against the live source-set output
        // and the configuration cache stores only the FileCollection.
        for (Map.Entry<String, String> e : userdev.environment().entrySet()) {
            String value = e.getValue();
            if (containsToken(value)) {
                task.environment(e.getKey(), new EnvVarCallable(
                        value, sourceRoots, assetsDir, nativesDir, versionMetadataFile, minecraftVersion));
            } else {
                task.environment(e.getKey(), value);
            }
        }

        // Program args.
        if (userdev.isPresent()) {
            // Userdev is the source of truth — every arg comes from the
            // runs.{type}.args list, with {token} placeholders resolved at
            // task time. The legacy hand-rolled args are intentionally NOT
            // applied: fml.startup.Client doesn't accept --gameDir /
            // --username / --accessToken / --versionType, and its --version
            // slot holds the loader version (already in userdev's args list)
            // rather than the MC version.
            List<String> argTemplates = new ArrayList<>(userdev.args());
            if (kind == RunKind.SERVER) {
                argTemplates.add("--nogui");
            }
            task.getArgumentProviders().add(new UserdevTokenArgsProvider(
                    argTemplates, versionMetadataFile, assetsDir, nativesDir,
                    sourceRoots, minecraftVersion));
        } else {
            // Fallback: legacy Mojang-vanilla-launcher arg shape, plus the
            // FML launch-target prefix when the active loader still uses
            // BootstrapLauncher (Forge today; NeoForge once was). Fabric and
            // Quilt's main class IS the launcher so launchTarget is null.
            String launchTarget = (kind == RunKind.CLIENT
                    ? activeLoader.clientLaunchTarget()
                    : activeLoader.serverLaunchTarget());
            if (launchTarget != null) {
                task.args("--launchTarget", launchTarget);
            }
            if (kind == RunKind.CLIENT) {
                task.args(
                        "--gameDir", runDir.getAbsolutePath(),
                        "--assetIndex", minecraftVersion,
                        "--username", "Player",
                        "--accessToken", "0",
                        "--versionType", "release",
                        "--version", minecraftVersion);
                task.getArgumentProviders().add(new AssetsDirArg(assetsDir.toPath()));
            } else {
                task.args("--nogui");
            }
        }

        // run/ doesn't exist on a fresh checkout; create it before launch so
        // the working-dir and downstream args resolve.
        task.doFirst("createRunDir", t -> ensureExists(runDir));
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

    private static boolean containsToken(String s) {
        return s != null && s.indexOf('{') >= 0 && s.indexOf('}') > s.indexOf('{');
    }

    private static void ensureExists(File dir) {
        if (!dir.exists() && !dir.mkdirs()) {
            throw new RuntimeException("Could not create run directory: " + dir);
        }
    }

    private static final Pattern TOKEN_PATTERN = Pattern.compile("\\{([a-zA-Z_][a-zA-Z0-9_]*)\\}");

    /**
     * Substitutes {@code {asset_index}} / {@code {assets_root}} /
     * {@code {source_roots}} / {@code {natives}} / {@code {mc_version}}
     * tokens in the supplied templates against build-time-resolved values.
     * Reads the version metadata file at task-execution time to recover
     * the asset index id (the asset index id ≠ the MC version in general).
     */
    private static String substituteTokens(
            String template,
            FileCollection sourceRoots,
            File assetsDir,
            File nativesDir,
            File versionMetadataFile,
            String minecraftVersion) {
        if (template == null || template.indexOf('{') < 0) {
            return template;
        }
        Matcher m = TOKEN_PATTERN.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String token = m.group(1);
            String replacement = switch (token) {
                case "asset_index" -> readAssetIndexId(versionMetadataFile);
                case "assets_root" -> assetsDir.getAbsolutePath();
                case "source_roots" -> sourceRoots.getFiles().stream()
                        .map(File::getAbsolutePath)
                        .collect(Collectors.joining(File.pathSeparator));
                case "natives" -> nativesDir.getAbsolutePath();
                case "mc_version" -> minecraftVersion;
                default -> m.group(); // leave unknown tokens intact
            };
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String readAssetIndexId(File versionMetadataFile) {
        try {
            String json = Files.readString(versionMetadataFile.toPath());
            VersionMetadata meta = new Gson().fromJson(json, VersionMetadata.class);
            if (meta == null || meta.assetIndex() == null || meta.assetIndex().id() == null) {
                throw new IOException("assetIndex.id missing in " + versionMetadataFile);
            }
            return meta.assetIndex().id();
        } catch (IOException e) {
            throw new RuntimeException(
                    "Could not read assetIndex.id from version metadata at " + versionMetadataFile
                            + " — has fetchVersionMetadata run? "
                            + "(:runClient depends on fetchAssets which depends on fetchAssetIndex"
                            + " which depends on fetchVersionMetadata; the file should exist by now.)",
                    e);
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
                resolved.add(substituteTokens(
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
            return substituteTokens(template, sourceRoots, assetsDir, nativesDir,
                    versionMetadataFile, minecraftVersion);
        }
    }

}
