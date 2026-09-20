package me.roundaround.allay;

import me.roundaround.allay.devworld.PrepareDevWorldTask;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.versions.VersionDefaultsCache;
import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AL-075: with {@code loader_version=latest} and no version cache, plugin
 * apply itself used to throw (a configurator resolved the sentinel at apply
 * time) — so the advertised {@code ./gradlew allayResolveVersions} failed
 * identically before the task could run. Apply must now complete in a
 * degraded version-resolve-only mode where the resolve task is reachable.
 */
class AllayPluginVersionResolveOnlyModeTest {

    @TempDir
    File projectDir;

    @TempDir
    File gradleUserHome;

    @Test
    void applyCompletesAndResolveTaskIsReachableWhenSentinelCacheMissing() throws Exception {
        Files.writeString(new File(projectDir, "gradle.properties").toPath(), String.join("\n",
                "group_id=com.example",
                "mod_id=examplemod",
                "mod_version=1.0.0",
                "minecraft_version=26.1",
                "loader=fabric",
                "loader_version=latest"));
        Project project = ProjectBuilder.builder()
                .withProjectDir(projectDir)
                .withGradleUserHomeDir(gradleUserHome)
                .build();

        // Must not throw — this is the regression.
        project.getPluginManager().apply(AllayPlugin.class);

        assertTrue(project.getTasks().getNames().contains("allayResolveVersions"),
                "the resolve task must be registered and reachable");
        assertTrue(project.getPluginManager().hasPlugin("java-library"),
                "degraded mode still yields a valid Java project for the IDE");
        assertFalse(project.getTasks().getNames().contains("patchGameJarForInjection"),
                "the per-loader configurator chain must be skipped in resolve-only mode");
        // The CI-facing verify task exists here purely so asking for it
        // fails with the empty-version-cache message rather than Gradle's
        // "task not found", which says nothing about the cause.
        assertTrue(project.getTasks().getNames().contains("allayVerifyDerivedVersions"),
                "the verify task must stay selectable so degraded mode reports its own reason");
        // Consumer build scripts declare `"libBundle"(...)` and
        // `"gametestImplementation"(...)` deps and customize
        // `tasks.named<PrepareDevWorldTask>("prepareDevWorld")` — all evaluate
        // before the task-graph check, so all must exist or the script itself
        // fails and allayResolveVersions is unreachable again.
        assertNotNull(project.getConfigurations().findByName(LibraryIdentity.BUNDLE_CONFIGURATION_NAME),
                "libBundle must exist so consumer dependency blocks evaluate");
        assertNotNull(project.getConfigurations().findByName(LibraryIdentity.BUNDLE_SOURCES_CONFIGURATION_NAME),
                "libBundleSources must exist alongside libBundle");
        assertNotNull(project.getConfigurations().findByName("gametestImplementation"),
                "the gametest source set must exist so consumer gametest dependency blocks evaluate");
        assertInstanceOf(PrepareDevWorldTask.class, project.getTasks().findByName("prepareDevWorld"),
                "prepareDevWorld must exist with its real type so typed customization blocks evaluate");
    }

    @Test
    void committedLockfileKeepsTheFullChainOnAFreshMachine() throws Exception {
        Files.writeString(new File(projectDir, "gradle.properties").toPath(), String.join("\n",
                "group_id=com.example",
                "mod_id=examplemod",
                "mod_version=1.0.0",
                "minecraft_version=26.1",
                "loader=fabric",
                "loader_version=latest"));
        File lockfile = new File(projectDir, VersionDefaultsCache.LOCKFILE_PATH);
        lockfile.getParentFile().mkdirs();
        Files.writeString(lockfile.toPath(), """
                {"minecraftVersion": "26.1", "fetchedAt": "2026-09-18T12:00:00Z",
                 "loaders": {"fabric": "0.19.0", "neoforge": null, "forge": null},
                 "fabricApi": null, "modMenu": null}
                """);
        // Fresh Gradle user home: no per-user version cache at all.
        Project project = ProjectBuilder.builder()
                .withProjectDir(projectDir)
                .withGradleUserHomeDir(gradleUserHome)
                .build();

        project.getPluginManager().apply(AllayPlugin.class);

        assertTrue(project.getTasks().getNames().contains("patchGameJarForInjection"),
                "with a committed lockfile the per-loader chain configures without a user cache");
        assertEquals("0.19.0", AllayProperties.read(project).resolvedLoaderVersion().get());
    }

    @Test
    void lockfileWithoutThisLoaderDegradesToResolveOnly() throws Exception {
        Files.writeString(new File(projectDir, "gradle.properties").toPath(), String.join("\n",
                "group_id=com.example",
                "mod_id=examplemod",
                "mod_version=1.0.0",
                "minecraft_version=26.1",
                "loader=forge",
                "loader_version=latest"));
        File lockfile = new File(projectDir, VersionDefaultsCache.LOCKFILE_PATH);
        lockfile.getParentFile().mkdirs();
        Files.writeString(lockfile.toPath(), """
                {"minecraftVersion": "26.1", "fetchedAt": "2026-09-18T12:00:00Z",
                 "loaders": {"fabric": "0.19.0", "neoforge": null, "forge": null},
                 "fabricApi": null, "modMenu": null}
                """);
        Project project = ProjectBuilder.builder()
                .withProjectDir(projectDir)
                .withGradleUserHomeDir(gradleUserHome)
                .build();

        project.getPluginManager().apply(AllayPlugin.class);

        assertTrue(project.getTasks().getNames().contains("allayResolveVersions"),
                "a loader that shipped after the lockfile was written must still reach the resolve task");
        assertFalse(project.getTasks().getNames().contains("patchGameJarForInjection"),
                "the per-loader chain can't configure without this loader's version");
    }
}
