package me.roundaround.allay.config;

import me.roundaround.allay.bootstrap.BootstrapLoaderSubprojectsTask;
import org.gradle.api.Project;

/**
 * Registers {@code bootstrapLoaderSubprojects} — a developer-convenience
 * task that scaffolds {@code fabric/}, {@code neoforge/}, {@code forge/}
 * subproject dirs for a multi-loader mod build (TASKS.md "Loader matrix").
 *
 * <p>Wired in {@link me.roundaround.allay.AllayPlugin} BEFORE the
 * {@code allay_disabled} early return so the task is available even when
 * the umbrella project sits in disabled mode (the typical multi-loader
 * umbrella shape — the umbrella has no loader of its own).
 */
public final class BootstrapConfigurator implements Configurator {

    @Override
    public void apply(Project project) {
        project.getTasks().register("bootstrapLoaderSubprojects",
                BootstrapLoaderSubprojectsTask.class, task ->
                        task.getParentDirectory().convention(
                                project.getLayout().getProjectDirectory()));
    }
}
