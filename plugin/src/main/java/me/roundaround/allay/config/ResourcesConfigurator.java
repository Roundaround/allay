package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import me.roundaround.allay.annotations.ProcessAnnotationsTask;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.resources.PopulateModResourcesTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.file.DuplicatesStrategy;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.language.jvm.tasks.ProcessResources;

/**
 * Registers {@link PopulateModResourcesTask} and folds its output into
 * the standard {@code processResources} task with INCLUDE duplicate
 * strategy (SPEC §5.5). Disabled in library mode (SPEC §4.5) — the
 * library publishes its own hand-written resources.
 *
 * <p>The active loader's {@code modManifestPath()} drives where the
 * patched manifest lands (e.g. {@code fabric.mod.json} for Fabric,
 * {@code META-INF/neoforge.mods.toml} for NeoForge).
 */
public final class ResourcesConfigurator implements Configurator {

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public ResourcesConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        TaskProvider<ProcessAnnotationsTask> processAnnotations =
                project.getTasks().named("processAnnotations", ProcessAnnotationsTask.class);

        TaskProvider<PopulateModResourcesTask> populate = project.getTasks().register(
                "populateModResources", PopulateModResourcesTask.class, task -> {
                    task.dependsOn(processAnnotations);
                    task.getScanResultFile().set(
                            processAnnotations.flatMap(ProcessAnnotationsTask::getOutputFile));

                    SourceSet main = project.getExtensions()
                            .getByType(JavaPluginExtension.class)
                            .getSourceSets()
                            .getByName(SourceSet.MAIN_SOURCE_SET_NAME);
                    // Pick the first project resources dir THAT EXISTS as the source root.
                    // The Java plugin's default src/main/resources may not exist on disk
                    // in fresh / barebones projects; setting the property to a missing
                    // path makes Gradle's @InputDirectory check fail. Multi-source-dir
                    // projects can expand this later.
                    main.getResources().getSrcDirs().stream()
                            .filter(java.io.File::isDirectory)
                            .findFirst()
                            .ifPresent(dir -> task.getProjectResourcesDir().set(dir));

                    task.getGroupId().set(properties.groupId);
                    task.getModId().set(properties.modId);
                    task.getModVersion().set(properties.modVersion);
                    task.getFullVersion().set(properties.fullVersion());
                    task.getMinecraftVersion().set(properties.minecraftVersion);
                    task.getLoaderVersion().set(properties.loaderVersion);
                    task.getAllayVersion().set(AllayVersion.read());
                    task.getFabricApiVersion().set(properties.fabricVersion);
                    task.getLoaderId().set(activeLoader.id());
                    task.getModManifestPath().set(activeLoader.modManifestPath());

                    task.getOutputDirectory().set(
                            project.getLayout().getBuildDirectory().dir("allay/resources"));
                });

        // Fold the output into processResources so the merged lang + generated mixin
        // configs + patched manifest end up inside the consumer's JAR alongside their
        // hand-written resources. INCLUDE strategy means our generated files override
        // any source file at the same path (the patched manifest replaces the source one).
        project.getTasks().named("processResources", ProcessResources.class, task -> {
            task.dependsOn(populate);
            task.from(populate.flatMap(PopulateModResourcesTask::getOutputDirectory));
            task.setDuplicatesStrategy(DuplicatesStrategy.INCLUDE);
        });

        // Library mode: disable the task. The library project ships hand-authored
        // resources and doesn't want them clobbered by the patcher.
        project.afterEvaluate(p -> {
            AllayExtension extension = p.getExtensions().getByType(AllayExtension.class);
            if (extension.isConfiguredForLibrary()) {
                populate.configure(t -> t.setEnabled(false));
            }
        });
    }
}
