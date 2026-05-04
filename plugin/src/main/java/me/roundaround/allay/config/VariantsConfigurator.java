package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.VariantsExtension;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.variants.VariantJarsTask;
import org.gradle.api.Project;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.jvm.tasks.Jar;

import java.util.Set;

/**
 * Registers {@link VariantJarsTask} (SPEC §5.10). The task is always
 * registered so build scripts and other configurators can reference it
 * by name at configuration time; in {@code afterEvaluate} it's disabled
 * if no user-declared variants exist or the project is in library mode,
 * making the BASE-only case a cheap no-op.
 *
 * <p>{@code assemble} always depends on the task: when disabled the edge
 * costs nothing, when enabled it produces the per-variant binary +
 * sources JARs.
 */
public final class VariantsConfigurator implements Configurator {

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public VariantsConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        TaskProvider<Jar> jarTask = project.getTasks().named("jar", Jar.class);
        TaskProvider<Jar> sourcesJarTask = project.getTasks().named("sourcesJar", Jar.class);

        TaskProvider<VariantJarsTask> variantJars = project.getTasks().register(
                "variantJars", VariantJarsTask.class, task -> {
                    task.dependsOn(jarTask, sourcesJarTask);
                    task.getInputJar().set(jarTask.flatMap(Jar::getArchiveFile));
                    task.getInputSourcesJar().set(sourcesJarTask.flatMap(Jar::getArchiveFile));
                    task.getLoaderId().set(activeLoader.id());
                    task.getModManifestPath().set(activeLoader.modManifestPath());
                    task.getOutputDirectory().set(
                            project.getLayout().getBuildDirectory().dir("variants"));
                    // Default to no variants so the @Input check passes even when the
                    // task ends up disabled. afterEvaluate either overrides this with
                    // the user's declared set or disables the task entirely.
                    task.getVariantNames().convention(Set.of());
                });

        project.getTasks().named("assemble").configure(task -> task.dependsOn(variantJars));

        project.afterEvaluate(p -> {
            AllayExtension extension = p.getExtensions().getByType(AllayExtension.class);
            VariantsExtension variants = extension.getVariants();
            if (!variants.hasUserVariants() || extension.isConfiguredForLibrary()) {
                variantJars.configure(task -> task.setEnabled(false));
                return;
            }
            variantJars.configure(task -> task.getVariantNames().set(variants.getNames()));
        });
    }
}
