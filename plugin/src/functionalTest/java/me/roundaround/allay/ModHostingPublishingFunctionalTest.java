package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;

import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Mod-hosting publishing wiring. The actual upload + patch
 * HTTP behavior is exhaustively covered by the per-platform client unit
 * tests against a localhost HttpServer; this functional suite asserts
 * the configurator-side wiring contract: tasks registered, dependency
 * graph correct, skip-vs-fail behavior on missing projectId / token.
 */
class ModHostingPublishingFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void allTasksRegisteredUnderAllayGroup() throws IOException {
        writeBuild("");
        String out = run("tasks", "--all").getOutput();
        for (String task : new String[]{
                "publishToModrinth", "publishToCurseForge",
                "updateModrinthCompatibility", "updateCurseForgeCompatibility", "updateCompatibility",
                "updateModrinthDescription", "updateCurseForgeDescription", "updateDescription",
                "publishMod"}) {
            assertTrue(out.contains(task), task + " registered: " + out);
        }
    }

    @Test
    void publishModDependsOnPlatformUploadsAndDescriptionRefresh() throws IOException {
        writeBuild("""
                tasks.register("printPublishMod") {
                    val pm = tasks.named("publishMod")
                    val deps = pm.get().taskDependencies.getDependencies(pm.get())
                            .map { it.name }.sorted()
                    doLast { println("PUBLISH_MOD_DEPS: " + deps) }
                }
                """);
        String out = run("printPublishMod").getOutput();
        assertTrue(out.contains("publishToModrinth"));
        assertTrue(out.contains("publishToCurseForge"));
        assertTrue(out.contains("updateDescription"));
        assertTrue(out.contains("assemble"),
                "publishMod also depends on assemble (artifacts must exist): " + out);
    }

    @Test
    void publishToModrinthSkipsSilentlyWhenProjectIdUnset() throws IOException {
        // No allay { modrinth { projectId = ... } } → silent skip.
        writeBuild("");
        String out = run("publishToModrinth").getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"),
                "Task succeeds without projectId — silent skip: " + out);
        assertTrue(out.contains("skipping publish"),
                "Lifecycle log explains the skip: " + out);
    }

    @Test
    void publishToModrinthFailsLoudWhenProjectIdSetButTokenMissing() throws IOException {
        writeBuild("""
                allay {
                    modrinth {
                        projectId = "abc123"
                    }
                }
                """);
        // No modrinth_token in gradle.properties — fail with explicit message.
        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments("publishToModrinth")
                .withProjectDir(projectDir)
                .buildAndFail();
        String out = result.getOutput();
        assertTrue(out.contains("modrinth_token is missing"),
                "Failure message names the missing credential: " + out);
    }

    @Test
    void curseForgePreviewTagsBothEnvironmentsByDefault() throws IOException {
        // CF rejects an upload carrying no Environment-group version (errorCode 1021),
        // so every file is tagged Client + Server unless the consumer narrows it.
        writeBuild("");
        String out = run("publishToCurseForge", "--preview").getOutput();
        assertTrue(out.contains("Client, Server"),
                "Preview shows both environments by default: " + out);
    }

    @Test
    void curseForgePreviewHonorsNarrowedEnvironments() throws IOException {
        writeBuild("""
                allay {
                    release {
                        environments("client")
                    }
                }
                """);
        String out = run("publishToCurseForge", "--preview").getOutput();
        assertTrue(out.contains("Environments"), "Preview has the row: " + out);
        assertFalse(out.contains("Client, Server"),
                "A client-only mod isn't tagged Server: " + out);
    }

    @Test
    void publishToCurseForgeSkipsSilentlyWhenProjectIdUnset() throws IOException {
        writeBuild("");
        String out = run("publishToCurseForge").getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"));
        assertTrue(out.contains("skipping publish"));
    }

    @Test
    void publishToCurseForgeFailsLoudWhenProjectIdSetButTokenMissing() throws IOException {
        writeBuild("""
                allay {
                    curseforge {
                        projectId = 67890
                    }
                }
                """);
        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments("publishToCurseForge")
                .withProjectDir(projectDir)
                .buildAndFail();
        String out = result.getOutput();
        assertTrue(out.contains("curseforge_token is missing"),
                "Failure message names the missing credential: " + out);
    }

    @Test
    void updateDescriptionShortCircuitsWhenNoPlatformsConfigured() throws IOException {
        // README.md absent + neither projectId — the task short-circuits without
        // even checking for the description file, so a project that never publishes
        // mod-hosting can still register the task.
        writeBuild("");
        String out = run("updateDescription").getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"),
                "Both platforms unconfigured + no README → succeeds: " + out);
        assertTrue(out.contains("Modrinth: projectId not set"));
        assertTrue(out.contains("CurseForge: projectId not set"));
    }

    @Test
    void updateDescriptionFailsWhenPlatformConfiguredButFileMissing() throws IOException {
        writeBuild("""
                allay {
                    modrinth {
                        projectId = "abc123"
                    }
                }
                """);
        // README.md absent + projectId set + token set → task throws on file check.
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                modrinth_token=fake-token
                """);
        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments("updateDescription")
                .withProjectDir(projectDir)
                .buildAndFail();
        String out = result.getOutput();
        assertTrue(out.contains("README.md") || out.contains("descriptionFile"),
                "Failure mentions the missing description source: " + out);
    }

    @Test
    void updateDescriptionWithReadmeAndNoPlatformsSucceedsAsNoop() throws IOException {
        writeBuild("");
        write(new File(projectDir, "README.md"), "# Test mod\n");
        String out = run("updateDescription").getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"),
                "No platforms → task succeeds: " + out);
        assertTrue(out.contains("Modrinth: projectId not set"),
                "Modrinth skip logged: " + out);
        assertTrue(out.contains("CurseForge: projectId not set"),
                "CurseForge skip logged: " + out);
    }

    @Test
    void updateCompatibilityRespectsPlatformScopeOption() throws IOException {
        writeBuild("");
        // No platforms set → both branches hit "skipped (projectId not set)" but the
        // task still completes. With --platform=modrinth, only the modrinth branch runs.
        String out = run("updateCompatibility", "--platform=modrinth").getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"));
        assertTrue(out.contains("Modrinth: skipped"),
                "Modrinth path executed: " + out);
        assertTrue(!out.contains("CurseForge: skipped"),
                "CurseForge path NOT executed when --platform=modrinth: " + out);
    }

    @Test
    void updateCompatibilityPreviewPrintsDryRunWithoutCredentials() throws IOException {
        // No platforms, no tokens — --preview must still render and touch no network.
        writeBuild("");
        String out = run("updateCompatibility", "--preview", "--add-version=26.1.2", "--add-loader=quilt",
                "--target-version=9.9.9+26.1-fabric").getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"), "preview needs no credentials: " + out);
        assertTrue(out.contains("dry run"), "labelled a dry run: " + out);
        assertTrue(out.contains("26.1.2"), "echoes the requested add: " + out);
        assertTrue(out.contains("Add loaders") && out.contains("quilt"), "echoes the loader add: " + out);
        assertTrue(out.contains("26.1.2, Fabric, Client, Server, Quilt"),
                "CurseForge target set folds the added loader in after the configured slugs: " + out);
        assertTrue(out.contains("9.9.9+26.1-fabric"), "--target-version overrides the build's own version: " + out);
        assertTrue(out.contains("unset"), "unconfigured platform flagged as would-skip: " + out);
    }

    @Test
    void updateModrinthDescriptionPreviewRendersBody() throws IOException {
        writeBuild("");
        // README with a token — preview must show the post-pipeline body (token expanded).
        write(new File(projectDir, "README.md"), "# ${MOD_ID} docs\n");
        String out = run("updateModrinthDescription", "--preview").getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"), "preview needs no credentials: " + out);
        assertTrue(out.contains("dry run"), "labelled a dry run: " + out);
        assertTrue(out.contains("testmod docs"), "token expanded in the rendered body: " + out);
    }

    @Test
    void loaderSubprojectFallsBackToRootReadme() throws IOException {
        // Multi-loader layout: the shared README lives at the repo root, but the
        // publishing configurator applies to each loader SUBPROJECT, which has no
        // README of its own. The default description source must fall back to the
        // root README rather than reporting it missing (regression: AL-072 — the
        // resolver read the subproject dir, so :loader:updateCurseForgeDescription
        // failed with "no README.md exists at the project root").
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "allay-mod-hosting-test"
                include("forge")
                """);
        write(new File(projectDir, "build.gradle.kts"),
                "plugins { id(\"me.roundaround.allay\") }\n");
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
        File forgeDir = new File(projectDir, "forge");
        assertTrue(forgeDir.mkdirs() || forgeDir.isDirectory());
        write(new File(forgeDir, "build.gradle.kts"),
                "plugins { id(\"me.roundaround.allay\") }\n");
        write(new File(forgeDir, "gradle.properties"), "loader=forge\n");

        // README ONLY at the repo root — never in the forge subproject.
        write(new File(projectDir, "README.md"), "# ${MOD_ID} docs\n");

        String out = run(":forge:updateCurseForgeDescription", "--preview").getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"), "preview needs no credentials: " + out);
        assertTrue(out.contains("testmod docs"),
                "loader subproject renders the root README (token expanded): " + out);
        assertTrue(!out.contains("no description file set"),
                "root README resolved, not reported missing: " + out);
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private void writeBuild(String extraScript) throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-mod-hosting-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                """ + extraScript);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }

    @Test
    void renderDescriptionsWritesOnePasteReadyFilePerHost() throws IOException {
        // The offline half of workflow 3: no projectIds, no tokens, no network.
        writeBuild("");
        write(new File(projectDir, "DESCRIPTION.md"), """
                # ${MOD_NAME}

                <details>
                <summary><b>Details</b> — <code>&lt;world&gt;/config</code></summary>
                Collapsible body.
                </details>

                See [Setup](#setup).

                <!-- modrinth:only -->Also on CurseForge.<!-- /modrinth:only -->
                <!-- curseforge:only -->Also on Modrinth.<!-- /curseforge:only -->
                """);

        String out = run("renderDescriptions").getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"), out);

        File releaseDir = new File(projectDir, "build/release");
        String modrinth = Files.readString(new File(releaseDir, "modrinth-description.md").toPath());
        String curseforge = Files.readString(new File(releaseDir, "curseforge-description.md").toPath());

        assertTrue(modrinth.contains("# testmod"), "tokens expanded: " + modrinth);
        assertTrue(modrinth.contains("<details>"), "Modrinth keeps collapsibles: " + modrinth);
        assertTrue(modrinth.contains("[Setup](#setup)"), "Modrinth keeps anchors: " + modrinth);
        assertTrue(modrinth.contains("Also on CurseForge."), modrinth);
        assertFalse(modrinth.contains("Also on Modrinth."), modrinth);

        assertFalse(curseforge.contains("<details>"), "CurseForge flavor unwraps: " + curseforge);
        assertTrue(curseforge.contains("### Details — `<world>/config`"), curseforge);
        assertTrue(curseforge.contains("See **Setup**."), curseforge);
        assertTrue(curseforge.contains("Also on Modrinth."), curseforge);
        assertFalse(curseforge.contains("Also on CurseForge."), curseforge);

        assertFalse(modrinth.contains("<!--"), "no marker comments survive: " + modrinth);
        assertFalse(curseforge.contains("<!--"), "no marker comments survive: " + curseforge);
    }

    @Test
    void descriptionFilePrefersDescriptionMdOverReadme() throws IOException {
        writeBuild("");
        write(new File(projectDir, "README.md"), "# Contributor docs\n");
        write(new File(projectDir, "DESCRIPTION.md"), "# Player-facing copy\n");

        run("renderDescriptions");
        String modrinth = Files.readString(
                new File(projectDir, "build/release/modrinth-description.md").toPath());
        assertEquals("# Player-facing copy\n", modrinth,
                "DESCRIPTION.md wins over README.md when both exist");
    }

    @Test
    void descriptionFileStillFallsBackToReadmeWhenNoDescriptionMd() throws IOException {
        writeBuild("");
        write(new File(projectDir, "README.md"), "# Only a README\n");

        run("renderDescriptions");
        String modrinth = Files.readString(
                new File(projectDir, "build/release/modrinth-description.md").toPath());
        assertTrue(modrinth.contains("Only a README"),
                "consumers that never split keep working: " + modrinth);
    }

    @Test
    void renderDescriptionsIsUpToDateOnSecondRun() throws IOException {
        // Unlike the update* tasks this is a real cacheable transform.
        writeBuild("");
        write(new File(projectDir, "DESCRIPTION.md"), "# Stable\n");

        run("renderDescriptions");
        String out = run("renderDescriptions").getOutput();
        assertTrue(out.contains("Task :renderDescriptions UP-TO-DATE")
                        || out.contains("up-to-date"),
                "unchanged source re-renders as UP-TO-DATE: " + out);
    }
}
