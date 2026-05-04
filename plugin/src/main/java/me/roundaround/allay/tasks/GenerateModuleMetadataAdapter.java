package me.roundaround.allay.tasks;

import me.roundaround.allay.variants.VariantJarsTask;
import org.gradle.api.Project;
import org.gradle.api.publish.tasks.GenerateModuleMetadata;
import org.gradle.api.tasks.TaskProvider;

/**
 * Tiny isolation point for the {@code GenerateModuleMetadata} ↔
 * {@code variantJars} dependency edge. {@code GenerateModuleMetadata}
 * lives in {@code org.gradle.api.publish.tasks} (only available once
 * {@code maven-publish} is applied) and there's a per-publication task
 * instance — using {@code tasks.withType(...).configureEach} captures
 * every one of them lazily, which is the right pattern.
 *
 * <p>Pulled out of {@code PublishingConfigurator} so the import surface
 * of that class stays small and so the wiring is callable from anywhere
 * else publication wiring lands.
 */
public final class GenerateModuleMetadataAdapter {

    private GenerateModuleMetadataAdapter() {
    }

    /**
     * Make every {@code GenerateModuleMetadata} task in the project
     * depend on {@code variantJarsTask}. Without this, the module-metadata
     * file can be generated before the variant artifacts exist and the
     * {@code .module} file would miss them entirely (SPEC §5.10).
     */
    public static void dependsOnVariantJars(Project project, TaskProvider<VariantJarsTask> variantJarsTask) {
        project.getTasks().withType(GenerateModuleMetadata.class).configureEach(task ->
                task.dependsOn(variantJarsTask));
    }
}
