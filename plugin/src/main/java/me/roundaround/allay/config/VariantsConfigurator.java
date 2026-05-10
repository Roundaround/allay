package me.roundaround.allay.config;

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.LibraryExtension;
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

            // When the consumer opted into library bundling, the standard
            // `jar` task is disabled by LibraryBundleConfigurator and
            // `shadowJar` produces the same archive file (its classifier is
            // set to ""). variantJars's input is already pointed at the
            // expected file path via jarTask.flatMap(...), but Gradle 9
            // strict task-dependency validation rejects reading a file
            // produced by a task we don't depend on. Re-point the input
            // and the task-dep edge at shadowJar in that case.
            LibraryExtension library = extension.getLibrary();
            if (library.isActive(properties.libraryId.getOrNull())) {
                TaskProvider<ShadowJar> shadowJarTask =
                        p.getTasks().named("shadowJar", ShadowJar.class);
                variantJars.configure(task -> {
                    task.dependsOn(shadowJarTask);
                    task.getInputJar().set(shadowJarTask.flatMap(ShadowJar::getArchiveFile));
                });
            }
        });
    }
}
