package me.roundaround.allay.config;

import me.roundaround.allay.Constants;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.LibraryExtension;
import me.roundaround.allay.dsl.LibraryIdentity;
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
 *       ({@code {projectDir}/.gradle/allay/}). That's where Phase 15's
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
        // Per-project cache directory — same path Phase 15's
        // ModHostingPublishingConfigurator uses for the
        // published-versions.json file, plus any future project-scoped
        // caches Allay introduces.
        File projectCache = new File(project.getProjectDir(), ".gradle/allay");
        project.getTasks().register("cleanAllayCache", Delete.class, task -> {
            task.setGroup("Allay");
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
            task.setGroup("Allay");
            task.setDescription("Deletes Allay's own artifacts (and the active library's group dir, "
                    + "if any) from Gradle's global module cache.");
            task.delete(project.provider(() -> deletionTargets(project, modulesCache)));
        });
    }

    /**
     * Compute the set of cache paths to delete. Always includes
     * Allay's own group ({@code me.roundaround/allay/}); also includes
     * the library's group directory when a library is active. Computed
     * at task-execution time via a {@code Provider} so the consumer
     * configuring {@code library_id} (in gradle.properties) after this
     * configurator runs is reflected.
     */
    private static List<File> deletionTargets(Project project, Path modulesCacheRoot) {
        List<File> targets = new ArrayList<>();
        // Allay's own coords: {Constants.GROUP}/{Constants.ARTIFACT}/.
        // Delete the artifact dir, not the whole group — leaves room for
        // sibling artifacts under me.roundaround/* that the consumer didn't
        // necessarily build with this plugin.
        targets.add(modulesCacheRoot
                .resolve(Constants.GROUP).resolve(Constants.ARTIFACT).toFile());

        // Plus the active library's full group dir, when one's configured.
        // The library is parameterized via the library_id property — a
        // consumer might bundle Trove instead of RoundaLib. Read the
        // property at task time to avoid stashing a stale value.
        Object libraryIdRaw = project.findProperty("library_id");
        AllayExtension extension = project.getExtensions().findByType(AllayExtension.class);
        if (libraryIdRaw instanceof String libraryId
                && !libraryId.isBlank()
                && extension != null) {
            LibraryExtension library = extension.getLibrary();
            if (library != null && library.isActive(libraryId)) {
                String libGroup = LibraryIdentity.parse(libraryId).group();
                targets.add(modulesCacheRoot.resolve(libGroup).toFile());
            }
        }
        return targets;
    }
}
