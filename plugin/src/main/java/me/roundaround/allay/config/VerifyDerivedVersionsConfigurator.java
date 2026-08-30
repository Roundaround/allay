package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.game.ExtractPackVersionTask;
import me.roundaround.allay.resources.PopulateModResourcesTask;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.verify.VerifyDerivedVersionsTask;
import org.gradle.api.Project;
import org.gradle.api.tasks.TaskProvider;

import java.util.Set;

/**
 * Registers {@code allayVerifyDerivedVersions}, the regression gate for
 * Allay's version-agnostic model.
 *
 * <p>Deliberately a Gradle task rather than a block of CI YAML: the same
 * assertions then run on a maintainer's laptop, fail with the same
 * message, and are testable like any other task. CI's only job is to call
 * it once per supported Minecraft version.
 */
public final class VerifyDerivedVersionsConfigurator implements Configurator {

    public static final String TASK_NAME = "allayVerifyDerivedVersions";

    /**
     * Tasks whose absence means Allay configured no loader chain for this
     * project. One per stage that a degraded (java-library-only) apply
     * would have skipped: resource derivation, compile-time game-JAR
     * patching, and the run configs.
     */
    private static final Set<String> REQUIRED_LOADER_CHAIN_TASKS = Set.of(
            "populateModResources",
            "patchGameJarForInjection",
            "runClient",
            "runServer");

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public VerifyDerivedVersionsConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        TaskProvider<PopulateModResourcesTask> populate =
                project.getTasks().named("populateModResources", PopulateModResourcesTask.class);
        TaskProvider<ExtractPackVersionTask> extractPackVersion =
                project.getRootProject().getTasks().named(
                        "extractPackVersion", ExtractPackVersionTask.class);

        TaskProvider<VerifyDerivedVersionsTask> verify = project.getTasks().register(
                TASK_NAME, VerifyDerivedVersionsTask.class, task -> {
                    task.setGroup(AllayTaskGroups.SETUP);
                    task.getEmittedResourcesDir().set(
                            populate.flatMap(PopulateModResourcesTask::getOutputDirectory));
                    task.getPackVersionFile().set(
                            extractPackVersion.flatMap(ExtractPackVersionTask::getOutputFile));
                    task.getMinecraftVersion().set(properties.minecraftVersion);
                    task.getLoaderId().set(activeLoader.id());
                    task.getModId().set(properties.modId);
                    task.getModManifestPath().set(activeLoader.modManifestPath());
                    task.getRequiredTaskNames().set(REQUIRED_LOADER_CHAIN_TASKS);
                    task.getReportFile().set(project.getLayout().getBuildDirectory()
                            .file("allay/verify/derived-versions.txt"));
                });

        // Task registration runs throughout the configurator chain, so the
        // name snapshot has to wait until every configurator has had its
        // turn. afterEvaluate is still configuration time, so the resolved
        // set serializes into the configuration cache like any other input.
        project.afterEvaluate(p -> {
            if (p.getExtensions().getByType(AllayExtension.class).isLibraryMode()) {
                // populateModResources is disabled in library mode, so there
                // is no derived output to verify.
                verify.configure(task -> task.setEnabled(false));
                return;
            }
            Set<String> present = Set.copyOf(p.getTasks().getNames());
            verify.configure(task -> task.getPresentTaskNames().set(present));
        });
    }
}
