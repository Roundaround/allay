package me.roundaround.allay.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.DatagenExtension;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.game.FetchGameJarsTask;
import me.roundaround.allay.game.ResolveGameLibrariesTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.UnknownTaskException;
import org.gradle.api.file.RegularFile;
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
import java.util.ArrayList;
import java.util.List;

/**
 * Registers the loader-neutral {@code runData} task that drives vanilla
 * data-generation. The task is a plain {@link JavaExec} that launches
 * trove-datagen's {@link #LAUNCHER_MAIN_CLASS DatagenLauncher} (a thin
 * wrapper over {@code net.minecraft.data.Main}) against the RAW client game
 * JAR + Mojang libraries + the consumer's compiled classes + the
 * (unrelocated) {@code libBundle} JARs — NO loader, NO launch profile. The
 * provider FQNs come from the {@code processAnnotations} scan output
 * ({@code @DataGen}-marked classes); the launcher constructs each provider
 * by no-arg constructor and runs it through vanilla's {@code DataGenerator}.
 *
 * <p>This is deliberately loader-neutral: data generation produces
 * loader-agnostic assets (recipes, loot tables, tags, models, lang), so it
 * neither needs nor wants the loader's launch profile on the classpath. The
 * scanned providers are recorded in {@link me.roundaround.allay.annotations.ScanResult}
 * but never written into any mod manifest (the patchers ignore that field).
 *
 * <p>Config-cache safety: nothing resolves at configuration time. The
 * classpath is wired through lazy {@link Provider}s; the program args are
 * supplied by {@link DatagenArgsProvider}, a {@link Serializable}
 * {@link CommandLineArgumentProvider} that reads the scan JSON at task time.
 * The run directory is created in a {@code doFirst}.
 *
 * <p>Registered immediately after {@link RunConfigConfigurator} in
 * {@code AllayPlugin}'s main configurator list, so it is automatically
 * skipped in umbrella / {@code allayDisabled} / loader-neutral-library modes
 * (those return before the main list is applied).
 */
public final class DatagenConfigurator implements Configurator {

    /** Fully-qualified main class of trove-datagen's vanilla launcher. */
    public static final String LAUNCHER_MAIN_CLASS = "me.roundaround.trove.datagen.DatagenLauncher";

    static final String RUN_DATA_TASK = "runData";

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public DatagenConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);
        DatagenExtension datagen = extension.getDatagen();

        SourceSet main = project.getExtensions()
                .getByType(JavaPluginExtension.class)
                .getSourceSets()
                .getByName(SourceSet.MAIN_SOURCE_SET_NAME);

        // Generated-output dir, resolved against the project directory. Added
        // as a resources srcDir so committed generated assets get packaged.
        // Gradle tolerates a missing/empty srcDir.
        Provider<File> outputDirProvider = datagen.getOutputDir()
                .map(dir -> project.file(dir));
        main.getResources().srcDir(datagen.getOutputDir());

        File runDir = new File(project.getProjectDir(), "run");

        TaskProvider<JavaExec> runData = project.getTasks().register(
                RUN_DATA_TASK, JavaExec.class, task -> {
                    task.setGroup(AllayTaskGroups.DATAGEN);
                    task.setDescription(
                            "Runs vanilla data generation (loader-neutral) for every @DataGen provider.");
                    task.getMainClass().set(LAUNCHER_MAIN_CLASS);
                    task.setWorkingDir(runDir);
                    task.jvmArgs("-Xmx2G");

                    // RAW client game JAR (no loader patches) from the root
                    // fetchGameJars task. Same flatMap pattern
                    // AnnotationsConfigurator uses for gameClientJar.
                    wireRawClientJar(project, task);
                    // Mojang libs from the root resolveGameLibraries task —
                    // every **/*.jar under the resolved libraries dir.
                    wireGameLibraries(project, task);
                    // The consumer's own compiled classes + processed
                    // resources (where vanilla finds existing data + the
                    // provider classes themselves).
                    SourceSetOutput mainOutput = main.getOutput();
                    task.classpath(project.files((Object) mainOutput));
                    // Unrelocated libBundle JARs (include trove-datagen +
                    // the launcher). Loader-neutral: NO launch profile, NO
                    // loader runtime.
                    wireLibBundle(project, task);

                    task.dependsOn(project.getTasks().named("compileJava"));
                    wireGameArtifactDependencies(project, task);

                    task.doFirst("createRunDir", t -> ensureExists(runDir));
                });

        // processAnnotations is registered by AnnotationsConfigurator, which
        // applies LATER than this configurator in AllayPlugin's list, so the
        // named() lookup can't happen eagerly here (it would throw
        // UnknownTaskException). Defer the scan-output wiring + dependsOn into
        // afterEvaluate, by which point every configurator has registered its
        // tasks. The arg provider reads the scan JSON at task-execution time.
        project.afterEvaluate(p -> {
            TaskProvider<me.roundaround.allay.annotations.ProcessAnnotationsTask> processAnnotations;
            try {
                processAnnotations = p.getTasks().named(
                        "processAnnotations",
                        me.roundaround.allay.annotations.ProcessAnnotationsTask.class);
            } catch (UnknownTaskException ex) {
                processAnnotations = null;
            }
            if (processAnnotations != null) {
                Provider<File> scanResultFile = processAnnotations
                        .flatMap(me.roundaround.allay.annotations.ProcessAnnotationsTask::getOutputFile)
                        .map(RegularFile::getAsFile);
                TaskProvider<me.roundaround.allay.annotations.ProcessAnnotationsTask> finalProcessAnnotations =
                        processAnnotations;
                runData.configure(task -> {
                    task.getArgumentProviders().add(new DatagenArgsProvider(
                            scanResultFile,
                            outputDirProvider,
                            properties.modId.get()));
                    task.dependsOn(finalProcessAnnotations);
                });
            }
            if (!datagen.getEnabled().get()) {
                runData.configure(t -> t.setEnabled(false));
            }
        });
    }

    /**
     * Wire the root project's {@code fetchGameJars} RAW client JAR onto the
     * task classpath. {@code GameArtifactConfigurator} hoists the fetch task
     * onto the root project; the cross-project {@code flatMap} wiring is a
     * standard Gradle pattern. The {@link UnknownTaskException} guard is
     * defensive (unit tests applying Allay to a bare {@code ProjectBuilder}
     * project omit the artifact configurator).
     */
    private static void wireRawClientJar(Project project, JavaExec task) {
        TaskProvider<FetchGameJarsTask> fetchGameJars;
        try {
            fetchGameJars = project.getRootProject().getTasks()
                    .named("fetchGameJars", FetchGameJarsTask.class);
        } catch (UnknownTaskException ex) {
            return;
        }
        task.classpath(project.files(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile)));
    }

    /**
     * Wire the root project's {@code resolveGameLibraries} output (every
     * {@code **}{@code /*.jar} under the resolved libraries dir) onto the
     * task classpath — same shape {@link RunConfigConfigurator} uses for the
     * vanilla Mojang libs the loader installers skip.
     */
    private static void wireGameLibraries(Project project, JavaExec task) {
        TaskProvider<ResolveGameLibrariesTask> resolveGameLibraries;
        try {
            resolveGameLibraries = project.getRootProject().getTasks()
                    .named("resolveGameLibraries", ResolveGameLibrariesTask.class);
        } catch (UnknownTaskException ex) {
            return;
        }
        task.classpath(project.files(resolveGameLibraries.map(t ->
                t.getLibrariesDirectory().get().getAsFileTree()
                        .matching(s -> s.include("**/*.jar")))));
    }

    /**
     * Wire the {@code libBundle} configuration's resolved (unrelocated) JARs
     * onto the task classpath. trove-datagen + the launcher itself arrive
     * via this configuration. No-op when the configuration doesn't exist.
     */
    private static void wireLibBundle(Project project, JavaExec task) {
        var bundle = project.getConfigurations().findByName(LibraryIdentity.BUNDLE_CONFIGURATION_NAME);
        if (bundle == null) {
            return;
        }
        task.classpath(project.files(bundle));
    }

    /**
     * Add explicit dependsOn edges to the root project's game-artifact tasks
     * so the RAW client JAR + Mojang libs exist before the launch. The
     * classpath {@code files(provider)} wiring above already implies these,
     * but the explicit edges keep the dependency graph obvious and survive
     * even if a provider returns empty during a unit-test fixture.
     */
    private static void wireGameArtifactDependencies(Project project, JavaExec task) {
        try {
            task.dependsOn(project.getRootProject().getTasks().named("fetchGameJars"));
        } catch (UnknownTaskException ignored) {
        }
        try {
            task.dependsOn(project.getRootProject().getTasks().named("resolveGameLibraries"));
        } catch (UnknownTaskException ignored) {
        }
    }

    private static void ensureExists(File dir) {
        if (!dir.exists() && !dir.mkdirs()) {
            throw new RuntimeException("Could not create run directory: " + dir);
        }
    }

    /**
     * Builds the {@code --output} / {@code --mod-id} / {@code --providers}
     * program args. The provider FQNs are read from the {@code processAnnotations}
     * scan JSON at task-execution time (the {@code datagenProviders} array),
     * so the list reflects whatever {@code @DataGen} classes the latest
     * compile produced. An empty provider set yields an empty
     * {@code --providers} string, which the launcher tolerates.
     *
     * <p>Captures only CC-safe state ({@link File}-yielding {@link Provider}s
     * and a {@link String}) and is {@link Serializable} so it round-trips
     * through the configuration cache.
     */
    static final class DatagenArgsProvider implements CommandLineArgumentProvider, Serializable {
        private final Provider<File> scanResultFile;
        private final Provider<File> outputDir;
        private final String modId;

        DatagenArgsProvider(Provider<File> scanResultFile, Provider<File> outputDir, String modId) {
            this.scanResultFile = scanResultFile;
            this.outputDir = outputDir;
            this.modId = modId;
        }

        @Override
        public Iterable<String> asArguments() {
            List<String> providers = readProviders(scanResultFile.get());
            return List.of(
                    "--output", outputDir.get().getAbsolutePath(),
                    "--mod-id", modId,
                    "--providers", String.join(",", providers));
        }

        private static List<String> readProviders(File scanJson) {
            List<String> providers = new ArrayList<>();
            if (scanJson == null || !scanJson.isFile()) {
                return providers;
            }
            try {
                JsonElement root = JsonParser.parseString(Files.readString(scanJson.toPath()));
                if (!root.isJsonObject()) {
                    return providers;
                }
                JsonObject obj = root.getAsJsonObject();
                JsonElement arr = obj.get("datagenProviders");
                if (arr == null || !arr.isJsonArray()) {
                    return providers;
                }
                for (JsonElement el : arr.getAsJsonArray()) {
                    providers.add(el.getAsString());
                }
            } catch (IOException e) {
                throw new RuntimeException(
                        "Could not read annotation scan output for runData providers from " + scanJson, e);
            }
            return providers;
        }
    }
}
