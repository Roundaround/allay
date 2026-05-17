package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import me.roundaround.allay.constants.GenerateConstantsTask;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.ConstantsExtension;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Registers the {@code generateConstants} task and wires its output
 * directory into the main source set so {@code compileJava} picks up the
 * generated constants class automatically (SPEC §5.7).
 *
 * <p>AL-035 dual-mode operation:
 * <ul>
 *   <li><b>Per-loader mode</b> ({@code activeLoader != null}) — the
 *       historical path. Output dir
 *       {@code {buildDir}/generated/sources/java/constants}; emits
 *       {@code LOADER} / {@code LOADER_VERSION} alongside the other
 *       always-included fields. When the project's parent is an Allay
 *       umbrella, the className default flips from {@code "Constants"} to
 *       {@code "{LoaderPascalCase}Constants"} so the umbrella's
 *       {@code Constants} and the loader's {@code FabricConstants} /
 *       {@code NeoForgeConstants} / etc. land in distinct files within
 *       the shared {@code generated} package. The loader also adds the
 *       umbrella's generated dir as an extra srcDir on its main source
 *       set, so the umbrella's class is compiled into every loader output
 *       the same way hand-written common code is.</li>
 *   <li><b>Umbrella mode</b> ({@code activeLoader == null}) — registers
 *       {@code generateConstants} on the umbrella project with a distinct
 *       output dir ({@code {buildDir}/generated/sources/java/constants-common}),
 *       a default className of {@code "Constants"}, and
 *       {@code includeLoaderFields = false} (the umbrella is loader-
 *       agnostic; the {@code LOADER} / {@code LOADER_VERSION} pair only
 *       makes sense on a per-loader Constants). The umbrella project may
 *       not have {@code java-library} applied — in that case the task is
 *       still registered but no source set wiring happens on the umbrella
 *       itself; loader subprojects pull the output in via their own
 *       srcDir hook.</li>
 * </ul>
 *
 * <p>Generation is gated on {@link ConstantsExtension#isEnabled()}.
 * Library mode ({@code configureForLibrary()}) disables generation
 * entirely.
 */
public final class ConstantsConfigurator implements Configurator {

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    /** Per-loader mode. {@code activeLoader} is the resolved loader profile. */
    public ConstantsConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    /** Umbrella mode — no active loader. Used by {@link me.roundaround.allay.AllayPlugin}'s umbrella branch. */
    public static ConstantsConfigurator forUmbrella(AllayProperties properties) {
        return new ConstantsConfigurator(properties, null);
    }

    @Override
    public void apply(Project project) {
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);
        ConstantsExtension constants = extension.getConstants();

        boolean isUmbrella = activeLoader == null;

        // Detect "this is a loader subproject under an Allay umbrella". The
        // parent's loaderVersion-absent check mirrors AllayPlugin.isUmbrellaProject
        // and rules out a non-umbrella Allay parent (a publishable Allay project
        // that happens to have child projects).
        Project parent = project.getParent();
        AllayExtension parentExtension = null;
        if (!isUmbrella && parent != null) {
            AllayExtension candidate = parent.getExtensions().findByType(AllayExtension.class);
            if (candidate != null) {
                AllayProperties parentProps = AllayProperties.read(parent);
                if (!parentProps.loaderVersion.isPresent() && !parent.getSubprojects().isEmpty()) {
                    parentExtension = candidate;
                }
            }
        }
        AllayExtension umbrellaExtension = parentExtension;

        // Default className: umbrella → "Constants"; per-loader under an
        // umbrella → "{LoaderPascalCase}Constants" so the two outputs land
        // in distinct files; per-loader without an umbrella → "Constants"
        // (back-compat for single-project consumers).
        String defaultClassName;
        if (isUmbrella) {
            defaultClassName = "Constants";
        } else if (umbrellaExtension != null) {
            defaultClassName = activeLoader.pascalCaseName() + "Constants";
        } else {
            defaultClassName = "Constants";
        }
        constants.getClassName().convention(defaultClassName);

        String outSubdir = isUmbrella
                ? "generated/sources/java/constants-common"
                : "generated/sources/java/constants";

        TaskProvider<GenerateConstantsTask> generateConstants = project.getTasks().register(
                "generateConstants", GenerateConstantsTask.class, task -> {
                    task.getGroupId().set(properties.groupId);
                    task.getModId().set(properties.modId);
                    task.getModVersion().set(properties.modVersion);
                    task.getMinecraftVersion().set(properties.minecraftVersion);
                    task.getFullVersion().set(properties.fullVersion());
                    task.getGradlePluginVersion().set(AllayVersion.read());
                    if (isUmbrella) {
                        // Umbrella is loader-agnostic — getLoader() / getLoaderVersion()
                        // stay unset (both @Optional) and the task omits the LOADER /
                        // LOADER_VERSION fields entirely. AL-035.
                        task.getIncludeLoaderFields().set(false);
                    } else {
                        task.getLoader().set(properties.loader);
                        // AL-010 sentinel resolution — the resolved Provider's
                        // .map() materializes when the task input is queried,
                        // which is task-execution time (after validateRequired
                        // has confirmed minecraft_version is set).
                        task.getLoaderVersion().set(properties.resolvedLoaderVersion());
                        task.getIncludeLoaderFields().set(true);
                    }
                    task.getClassName().set(constants.getClassName());

                    // Provider chain so DSL state is read at task input materialization,
                    // not at config time. ConstantsExtension is mutable until evaluation
                    // finishes; the lazy read picks up whichever final value the user
                    // configured.
                    task.getUserValues().set(project.provider(() -> copyAsObjectMap(constants.getValues())));
                    task.getGenerateConstantsClass().set(project.provider(constants::isEnabled));

                    // AL-035 clash check: when running on a per-loader subproject under
                    // an Allay umbrella, pass the umbrella's effective className as a
                    // lazy Provider. The task itself does the equality check at run
                    // time (not config time) per the AL-035 design note.
                    if (umbrellaExtension != null) {
                        task.getUmbrellaClassName().set(umbrellaExtension.getConstants().getClassName());
                        task.getUmbrellaProjectPath().set(parent.getPath());
                    }

                    task.getOutputDirectory().set(
                            project.getLayout().getBuildDirectory().dir(outSubdir));
                });

        // Wire the task's output dir into the main source set lazily so compileJava
        // sees the generated sources. Skipped in library mode (SPEC §4.5). Umbrella
        // projects may not have java-library applied — in that case the source set
        // wiring is a no-op on the umbrella itself, but per-loader subprojects still
        // pull the umbrella's generated dir into their own source sets below.
        project.afterEvaluate(p -> {
            if (extension.isConfiguredForLibrary()) {
                generateConstants.configure(t -> t.setEnabled(false));
                return;
            }
            JavaPluginExtension java = p.getExtensions().findByType(JavaPluginExtension.class);
            if (java != null) {
                SourceSet main = java.getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME);
                main.getJava().srcDir(generateConstants);

                // Per-loader subproject under an Allay umbrella: also pull the
                // umbrella's generated dir into the main source set so the
                // umbrella's Constants.java is compiled into this loader's output
                // (same shape as the hand-written common/ srcDir wiring consumers
                // do for shared code). The TaskProvider lookup happens in
                // afterEvaluate so the umbrella's plugin has already registered
                // its own generateConstants by the time we ask for it.
                if (umbrellaExtension != null) {
                    TaskProvider<GenerateConstantsTask> umbrellaGenerate =
                            parent.getTasks().named("generateConstants", GenerateConstantsTask.class);
                    main.getJava().srcDir(umbrellaGenerate);
                }
            }
        });
    }

    /**
     * Copy the typed user-values map to {@code Map<String, Object>} so it
     * round-trips cleanly through Gradle's {@code MapProperty} (which
     * needs an Object-erased view to avoid type-token issues with the
     * {@code Object} value parameter).
     */
    private static Map<String, Object> copyAsObjectMap(Map<String, Object> source) {
        return new LinkedHashMap<>(source);
    }
}
