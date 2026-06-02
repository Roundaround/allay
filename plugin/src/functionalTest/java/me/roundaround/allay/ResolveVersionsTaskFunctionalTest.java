package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AL-010 half 2: TestKit driver for {@code :allayResolveVersions}.
 * Runs only the task-registration / wiring path — does NOT exercise
 * the real network fetch (that would hit live mavens, which is
 * hermetic-unfriendly and slow). The HTTP-fetcher behavior is covered
 * by {@code VersionFetcherTest} against a localhost fixture; this
 * test pins:
 *
 * <ul>
 *   <li>The task is registered under the {@code allay} group.</li>
 *   <li>The task is reachable on an {@code allay_disabled=true}
 *       subproject (a maintainer staging an MC version bump on a
 *       sidelined loader subproject must be able to populate the
 *       cache before flipping disabled back to false).</li>
 *   <li>The {@code --mc} CLI option is wired so a maintainer can
 *       target an MC version different from the project's own.</li>
 * </ul>
 *
 * <p>End-to-end resolution against a live network — including
 * cache-overrides-table behavior in practice — lives in
 * {@code scripts/maintainer-smoke.md}.
 */
class ResolveVersionsTaskFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void allayResolveVersionsAppearsInTaskList() throws IOException {
        writeMinimalProject();

        String out = run("tasks", "--group", "allay setup").getOutput();

        assertTrue(out.contains("allayResolveVersions"),
                ":allayResolveVersions registered under the 'allay setup' group: " + out);
        assertTrue(out.contains("Fetch latest stable versions from the canonical mavens"),
                "Task description present in task list: " + out);
    }

    @Test
    void taskRegisteredEvenOnDisabledProject() throws IOException {
        // allay_disabled=true is the scaffold-then-stage workflow: the
        // subproject sits in disabled mode while the maintainer
        // refreshes its version cache for the new MC. VersionsConfigurator
        // runs before the disabled early-return so the task must still
        // be reachable here.
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-resolve-versions-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                allay_disabled=true
                minecraft_version=26.1
                """);

        // Dry-run gets the task into the graph + reports it without
        // running the @TaskAction (which would hit live network).
        String out = run("allayResolveVersions", "--dry-run",
                "--no-configuration-cache").getOutput();
        assertTrue(out.contains(":allayResolveVersions"),
                ":allayResolveVersions reachable on allay_disabled project: " + out);
    }

    @Test
    void taskAcceptsMcCliOption() throws IOException {
        // --mc CLI flag overrides the project's minecraft_version. Don't
        // run the action body (would hit real network); just confirm
        // the task graph builds without an option-parse error.
        writeMinimalProject();

        // Dry-run lists the task that would have run.
        BuildResult result = run(
                "allayResolveVersions", "--mc", "26.2",
                "--dry-run", "--no-configuration-cache");
        String out = result.getOutput();

        assertTrue(out.contains(":allayResolveVersions"),
                ":allayResolveVersions in dry-run graph: " + out);
    }

    private void writeMinimalProject() throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-resolve-versions-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
