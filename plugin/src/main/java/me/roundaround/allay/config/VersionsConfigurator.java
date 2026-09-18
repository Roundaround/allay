package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.versions.ResolveVersionsTask;
import me.roundaround.allay.versions.VersionDefaultsCache;
import org.gradle.api.Project;

import java.io.File;

/**
 * Registers {@code :allayResolveVersions} — the maintainer-invoked
 * task that fetches the latest stable versions
 * for the current MC version from the canonical mavens + Fabric meta
 * API and writes them to the per-user version cache.
 *
 * <p>Applied unconditionally (before the {@code allay_disabled} /
 * umbrella early-return checks) so the task is reachable even on a
 * project that doesn't otherwise compile — a maintainer staging an
 * MC version bump needs to be able to populate the cache before
 * flipping {@code allay_disabled} back to {@code false}.
 *
 * <p>The task's {@code minecrafVersion} input is conventioned from the
 * project's {@code minecraft_version} property when set; the
 * {@code --mc <version>} CLI option overrides at task-run time so the
 * task works in two distinct flows:
 *
 * <ul>
 *   <li><strong>Same project, current MC</strong>: just
 *       {@code ./gradlew :allayResolveVersions} — picks up
 *       {@code minecraft_version} from {@code gradle.properties}.</li>
 *   <li><strong>Pre-populating a future MC</strong>:
 *       {@code ./gradlew :allayResolveVersions --mc 26.2} — writes
 *       the cache for a version the project itself doesn't yet
 *       target.</li>
 * </ul>
 */
public final class VersionsConfigurator implements Configurator {

    private final AllayProperties properties;

    public VersionsConfigurator(AllayProperties properties) {
        this.properties = properties;
    }

    @Override
    public void apply(Project project) {
        project.getTasks().register("allayResolveVersions", ResolveVersionsTask.class, task -> {
            task.setGroup(AllayTaskGroups.SETUP);
            task.setDescription(
                    "Fetch latest stable versions from the canonical mavens"
                            + " and write them to the per-user Allay version cache"
                            + " and the committed gradle/allay-versions.json lockfile."
                            + " Must be run after every minecraft_version change"
                            + " when using 'latest' sentinels in gradle.properties.");

            // Convention wires the project's minecraft_version property
            // into the task; --mc CLI override (declared via @Option on
            // the property) wins over the convention at run time.
            task.getMinecraftVersion().convention(properties.minecraftVersion);

            File cacheRootFile = properties.allayCacheRoot().toFile();
            task.getAllayCacheRoot().set(cacheRootFile);
            task.getProjectMinecraftVersion().set(properties.minecraftVersion);
            task.getLockfile().set(project.getRootProject().getLayout()
                    .getProjectDirectory().file(VersionDefaultsCache.LOCKFILE_PATH));
        });
    }
}
