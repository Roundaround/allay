package me.roundaround.allay.config;

import me.roundaround.allay.annotations.ProcessAnnotationsTask;
import me.roundaround.allay.dsl.AllayExtension;
import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;

/**
 * Registers the {@code processAnnotations} task and gates it on the
 * {@link me.roundaround.allay.dsl.AnnotationsExtension AnnotationsExtension}
 * effective state (SPEC §5.6, §6 — "Skipped if all annotation features
 * disabled").
 *
 * <p>The task is always registered so {@code ./gradlew tasks --group Allay}
 * surfaces it consistently; in afterEvaluate it's disabled when no
 * annotation feature is on. Disabled tasks still appear in the task list
 * (with their "disabled" status), which is the right UX for a feature
 * toggle.
 */
public final class AnnotationsConfigurator implements Configurator {

    @Override
    public void apply(Project project) {
        TaskProvider<ProcessAnnotationsTask> processAnnotations = project.getTasks().register(
                "processAnnotations", ProcessAnnotationsTask.class, task -> {
                    SourceSet main = project.getExtensions()
                            .getByType(JavaPluginExtension.class)
                            .getSourceSets()
                            .getByName(SourceSet.MAIN_SOURCE_SET_NAME);
                    task.getProjectClasses().from(main.getOutput().getClassesDirs());
                    task.getOutputFile().set(
                            project.getLayout().getBuildDirectory().file("allay/annotations/out.json"));
                    task.dependsOn(project.getTasks().named("compileJava"));
                });

        // AnnotationsExtension.isEnabled() applies the bidirectional propagation rules
        // (parent → children, all-children-off → parent), so this single check is enough.
        project.afterEvaluate(p -> {
            AllayExtension extension = p.getExtensions().getByType(AllayExtension.class);
            if (!extension.getAnnotations().isEnabled()) {
                processAnnotations.configure(t -> t.setEnabled(false));
            }
        });
    }
}
