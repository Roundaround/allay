package me.roundaround.allay.config;

import me.roundaround.allay.devworld.PrepareDevWorldTask;
import org.gradle.api.Project;

/**
 * Registers {@link PrepareDevWorldTask} (SPEC §5.11) with the conventional
 * defaults: {@code {projectDir}/run/} as the working directory, all three
 * gating toggles on, the four {@code options.txt} value defaults from
 * SPEC.
 *
 * <p>Consumers customize values via
 * {@code tasks.named<PrepareDevWorldTask>("prepareDevWorld") { ... }} —
 * no separate DSL extension. The task is registered unconditionally; it's
 * always available even in non-bundling and library-mode projects since
 * it doesn't interact with the bundling pipeline.
 */
public final class DevWorldConfigurator implements Configurator {

    @Override
    public void apply(Project project) {
        project.getTasks().register("prepareDevWorld", PrepareDevWorldTask.class, task -> {
            task.getWorkingDirectory().convention(
                    project.getLayout().getProjectDirectory().dir("run"));
            task.getInitializeOptionsTxt().convention(true);
            task.getOverwriteOptionsTxt().convention(true);
            task.getOptionsTxtWidth().convention(1920);
            task.getOptionsTxtHeight().convention(1080);
            task.getOptionsTxtSoundMaster().convention(0.69);
            task.getOptionsTxtSoundMusic().convention(0.0);
            task.getOptionsTxtNarrator().convention(0);
            task.getInitializeEulaTxt().convention(true);
        });
    }
}
