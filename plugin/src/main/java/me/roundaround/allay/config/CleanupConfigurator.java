package me.roundaround.allay.config;

import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.Constants;
import org.gradle.api.Project;
import org.gradle.api.tasks.Delete;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Per-project cleanup tasks (SPEC §6 task table).
 *
 * <ul>
 *   <li>{@code cleanAllayCache} — wipes the per-project Allay cache
 *       ({@code {projectDir}/.gradle/allay/}). That's where 
 *       {@code release/published-versions.json} lives, plus any future
 *       project-scoped cache files. Force-clear gives the consumer a
 *       fresh slate after a release-publishing experiment goes
 *       sideways.</li>
 *   <li>{@code deleteCachedPlugin} — wipes Allay's own artifacts AND
 *       the active library's group dir from Gradle's global module
 *       cache ({@code {gradleHome}/caches/modules-2/files-2.1/}). Use
 *       case: a fresh {@code publishToMavenLocal} of the plugin OR the
 *       library, where the consumer needs Gradle's resolver to
 *       re-fetch instead of hitting its cached copy.</li>
 * </ul>
 *
 * <p>Game-artifact cleanup ({@code cleanGameArtifacts}) lives in
 * {@link GameArtifactConfigurator} since that's the configurator that
 * owns the cache directory it's deleting.
 */
public final class CleanupConfigurator implements Configurator {

    @Override
    public void apply(Project project) {
        // Per-project cache directory — same path 
        // ModHostingPublishingConfigurator uses for the
        // published-versions.json file, plus any future project-scoped
        // caches Allay introduces.
        File projectCache = new File(project.getProjectDir(), ".gradle/allay");
        project.getTasks().register("cleanAllayCache", Delete.class, task -> {
            task.setGroup(AllayTaskGroups.CLEANUP);
            task.setDescription("Deletes Allay's per-project cache directory ({projectDir}/.gradle/allay/).");
            task.delete(projectCache);
        });

        // Gradle global module cache — wipe Allay's own published artifacts
        // AND the active library's group dir (when the consumer opted into
        // a library). Resolves at task time so changes to library.coordinates
        // between builds get picked up.
        Path modulesCache = project.getGradle().getGradleUserHomeDir().toPath()
                .resolve("caches/modules-2/files-2.1");
        project.getTasks().register("deleteCachedPlugin", Delete.class, task -> {
            task.setGroup(AllayTaskGroups.CLEANUP);
            task.setDescription("Deletes Allay's own artifacts (and the active library's group dir, "
                    + "if any) from Gradle's global module cache.");
            task.delete(project.provider(() -> deletionTargets(project, modulesCache)));
        });
    }

    /**
     * Compute the set of cache paths to delete. Includes Allay's own
     * artifact dir, plus the group dirs of every library currently on
     * {@code libBundle}. Computed at task-execution time so dep changes
     * between builds are reflected.
     *
     * <p>Library groups are read from the configuration's declared deps
     * (NOT resolved) — that's enough for the cache-path computation
     * since each dep's coordinate carries its group as a string.
     */
    private static List<File> deletionTargets(Project project, Path modulesCacheRoot) {
        List<File> targets = new ArrayList<>();
        // Allay's own coords: {Constants.GROUP}/{Constants.ARTIFACT}/.
        // Delete the artifact dir, not the whole group — leaves room for
        // sibling artifacts under me.roundaround/* that the consumer didn't
        // necessarily build with this plugin.
        targets.add(modulesCacheRoot
                .resolve(Constants.GROUP).resolve(Constants.ARTIFACT).toFile());

        var bundle = project.getConfigurations().findByName(
                me.roundaround.allay.dsl.LibraryIdentity.BUNDLE_CONFIGURATION_NAME);
        if (bundle != null) {
            // Use a Set to dedupe — multiple deps from the same group
            // would otherwise add the same path twice.
            java.util.Set<String> uniqueGroups = new java.util.LinkedHashSet<>();
            for (var dep : bundle.getDependencies()) {
                if (dep.getGroup() != null && !dep.getGroup().isBlank()) {
                    uniqueGroups.add(dep.getGroup());
                }
            }
            for (String group : uniqueGroups) {
                targets.add(modulesCacheRoot.resolve(group).toFile());
            }
        }
        return targets;
    }
}
