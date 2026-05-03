package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import me.roundaround.allay.constants.GenerateConstantsTask;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.ConstantsExtension;
import me.roundaround.allay.dsl.VariantsExtension;
import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Registers the {@code generateConstants} task and wires its output
 * directory into the main source set so {@code compileJava} picks up the
 * generated {@code Constants.java} (and {@code Variant.java} when
 * variants are configured) automatically (SPEC §5.7).
 *
 * <p>Generation is gated on {@link ConstantsExtension#isEnabled()} OR
 * {@link VariantsExtension#hasUserVariants()} — variants need
 * {@code Constants.ACTIVE_VARIANT} to be a valid {@code Variant} value,
 * so generating Variant without Constants would leave callers with a
 * dangling reference. Library mode ({@code configureForLibrary()})
 * disables generation entirely.
 */
public final class ConstantsConfigurator implements Configurator {

    private final AllayProperties properties;

    public ConstantsConfigurator(AllayProperties properties) {
        this.properties = properties;
    }

    @Override
    public void apply(Project project) {
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);
        ConstantsExtension constants = extension.getConstants();
        VariantsExtension variants = extension.getVariants();

        TaskProvider<GenerateConstantsTask> generateConstants = project.getTasks().register(
                "generateConstants", GenerateConstantsTask.class, task -> {
                    task.getGroupId().set(properties.groupId);
                    task.getModId().set(properties.modId);
                    task.getModVersion().set(properties.modVersion);
                    task.getMinecraftVersion().set(properties.minecraftVersion);
                    task.getFullVersion().set(properties.fullVersion());
                    task.getGradlePluginVersion().set(AllayVersion.read());
                    task.getActiveVariant().set(properties.activeVariant);

                    // Provider chains so DSL state is read at task input materialization,
                    // not at config time. ConstantsExtension/VariantsExtension are mutable
                    // until evaluation finishes; lazy reads pick up whichever final value
                    // the user configured.
                    task.getUserValues().set(project.provider(() -> copyAsObjectMap(constants.getValues())));
                    task.getVariantNames().set(project.provider(variants::getNames));
                    task.getGenerateConstantsClass().set(project.provider(() ->
                            constants.isEnabled() || variants.hasUserVariants()));
                    task.getGenerateVariantEnum().set(project.provider(variants::hasUserVariants));

                    task.getOutputDirectory().set(
                            project.getLayout().getBuildDirectory().dir("generated/sources/java/constants"));
                });

        // Wire the task's output dir into the main source set lazily so compileJava
        // sees the generated sources. Skipped in library mode (SPEC §4.5).
        project.afterEvaluate(p -> {
            if (extension.isConfiguredForLibrary()) {
                generateConstants.configure(t -> t.setEnabled(false));
                return;
            }
            JavaPluginExtension java = p.getExtensions().getByType(JavaPluginExtension.class);
            SourceSet main = java.getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME);
            main.getJava().srcDir(generateConstants);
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
