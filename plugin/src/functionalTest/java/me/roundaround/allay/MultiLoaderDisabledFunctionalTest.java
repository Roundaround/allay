package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AL-014: locks the umbrella-scale {@code allay_disabled=true} gate.
 *
 * <p>{@link AllayDisabledFunctionalTest} pins the gate at single-project
 * scope; this test runs the same contract under the three-loader umbrella
 * shape (single root, {@code fabric/} + {@code neoforge/} + {@code forge/}
 * children, two of three children disabled). The interaction worth pinning
 * is the cross between AL-001 umbrella mode (root carries the shared DSL,
 * has no {@code loader_version}, with subprojects) and the SPEC §3.2
 * "temporarily shelved loader" workflow (a loader whose
 * {@code loader_version} hasn't caught up yet flips its
 * {@code allay_disabled=true}).
 *
 * <p>Three things the umbrella scope adds that single-project can't
 * exercise:
 * <ul>
 *   <li>The umbrella's DSL inheritance must still reach the one enabled
 *       loader — the disabled-state branch in {@code AllayPlugin.apply}
 *       short-circuits before the configurator chain, but
 *       {@code ExtensionsConfigurator} runs <em>before</em> the gate so
 *       even disabled subprojects get the {@code allay {}} extension
 *       wired up (otherwise an umbrella declaring shared DSL would
 *       fail-fast when any child is disabled).</li>
 *   <li>The umbrella's own gate behavior is unaffected by which children
 *       are disabled — every child runs the gate independently.</li>
 *   <li>Cross-project Gradle invocations targeting a disabled child must
 *       complete cleanly (no required-property failure, no Allay-task
 *       resolution attempts).</li>
 * </ul>
 */
class MultiLoaderDisabledFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void umbrellaWithTwoOfThreeLoadersDisabledBuildsCleanly() throws IOException {
        // Root: umbrella mode (no loader_version, three subprojects), declares
        // the shared identity at the project-property layer.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "multi-loader-disabled"
                include(":fabric")
                include(":neoforge")
                include(":forge")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=multi-loader-disabled
                mod_version=0.1.0
                minecraft_version=26.1
                """);
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    release {
                        // Shared umbrella DSL — flows into the one enabled child.
                        versionType = "beta"
                    }
                }
                """);

        // Fabric: enabled, fully configured.
        writeLoader(new File(projectDir, "fabric"),
                "loader=fabric\nloader_version=0.16.0\n", null);
        // NeoForge + Forge: deliberately disabled (e.g. a 26.1 mod stage where
        // the NF / Forge builds haven't caught up yet). loader_version is
        // intentionally absent on both — the gate must suppress the validation
        // failure that would otherwise fire.
        writeLoader(new File(projectDir, "neoforge"),
                "loader=neoforge\nallay_disabled=true\n", null);
        writeLoader(new File(projectDir, "forge"),
                "loader=forge\nallay_disabled=true\n", null);

        // Walk every subproject's task list. A top-level `gradle tasks` only
        // dumps the root project; we want each child's view independently so
        // the disabled assertions are explicit per-loader.
        BuildResult result = run(
                ":fabric:tasks", "--group", "Allay", "--all",
                ":neoforge:tasks", "--group", "Allay", "--all",
                ":forge:tasks", "--group", "Allay", "--all");

        String out = result.getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"),
                "Disabled siblings don't break the umbrella build: " + out);

        // Fabric (enabled): the canonical Allay tasks must be registered.
        assertTrue(out.contains("runClient"),
                "Fabric (enabled) registers Allay run tasks: " + out);

        // The two disabled subprojects must each have logged the disabled-state
        // lifecycle message (one per child). Two occurrences total.
        int disabledOccurrences = countOccurrences(out, "Allay disabled for this project");
        assertTrue(disabledOccurrences >= 2,
                "Both disabled subprojects emit the disabled-state log "
                        + "(expected >= 2 occurrences, got " + disabledOccurrences + "): " + out);
    }

    @Test
    void disabledChildHelpInvocationSucceedsWithoutRequiredProperties() throws IOException {
        // Cross-project Gradle invocation targeting a disabled child must not
        // fail validation, even though the child's loader_version + identity
        // properties are absent. Single-project AllayDisabledFunctionalTest
        // covers the standalone shape; this guards the multi-project path
        // through Gradle's project-isolation boundaries.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "multi-loader-disabled-help"
                include(":fabric")
                include(":neoforge")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=multi-loader-disabled-help
                mod_version=0.1.0
                minecraft_version=26.1
                """);
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);

        writeLoader(new File(projectDir, "fabric"),
                "loader=fabric\nloader_version=0.16.0\n", null);
        // NeoForge child: required properties all absent; allay_disabled=true
        // is what keeps the build green.
        writeLoader(new File(projectDir, "neoforge"),
                "allay_disabled=true\n", null);

        BuildResult result = run(":neoforge:help");
        String out = result.getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"),
                "Direct :neoforge:help on a disabled subproject succeeds: " + out);
        assertTrue(out.contains("Allay disabled for this project"),
                "Disabled lifecycle log fires on the addressed child: " + out);
    }

    @Test
    void umbrellaDslStillReachesTheEnabledChildEvenWithDisabledSiblings() throws IOException {
        // Pin the contract that disabling sibling subprojects doesn't break
        // the umbrella → enabled-child convention wiring. The umbrella's
        // ExtensionsConfigurator runs unconditionally (before the disabled
        // gate), so even a disabled sibling has the AllayExtension and
        // inherits the parent's values — but most importantly, the enabled
        // child still resolves its inherited convention values correctly.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "umbrella-disabled-inherit"
                include(":fabric")
                include(":neoforge")
                include(":forge")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=umbrella-disabled-inherit
                mod_version=0.1.0
                minecraft_version=26.1
                """);
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    modrinth {
                        projectId = "umbrella-slug"
                    }
                    release {
                        versionType = "beta"
                    }
                }
                """);

        // Fabric: the one enabled child — echoes its inherited DSL.
        writeLoader(new File(projectDir, "fabric"),
                "loader=fabric\nloader_version=0.16.0\n", """
                tasks.register("printDsl") {
                    val ext = project.extensions.getByType(me.roundaround.allay.dsl.AllayExtension::class.java)
                    val modrinthId = ext.modrinth.projectId.get()
                    val versionType = ext.release.versionType.get()
                    doLast {
                        println("FABRIC_MODRINTH_ID: " + modrinthId)
                        println("FABRIC_VERSION_TYPE: " + versionType)
                    }
                }
                """);
        writeLoader(new File(projectDir, "neoforge"),
                "loader=neoforge\nallay_disabled=true\n", null);
        writeLoader(new File(projectDir, "forge"),
                "loader=forge\nallay_disabled=true\n", null);

        BuildResult result = run(":fabric:printDsl");
        String out = result.getOutput();

        assertTrue(out.contains("FABRIC_MODRINTH_ID: umbrella-slug"),
                "modrinth.projectId still inherits when siblings are disabled: " + out);
        assertTrue(out.contains("FABRIC_VERSION_TYPE: beta"),
                "release.versionType still inherits when siblings are disabled: " + out);
    }

    @Test
    void disabledChildSkipsAllAllayTaskRegistrations() throws IOException {
        // Inverse contract: explicitly assert that EVERY Allay-registered
        // task name is absent from a disabled child's task list. The
        // single-project AllayDisabledFunctionalTest checks this against
        // a hand-coded subset; doing the same under the umbrella locks the
        // negative space at multi-project scope too.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "disabled-no-tasks"
                include(":fabric")
                include(":neoforge")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=disabled-no-tasks
                mod_version=0.1.0
                minecraft_version=26.1
                """);
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);

        writeLoader(new File(projectDir, "fabric"),
                "loader=fabric\nloader_version=0.16.0\n", null);
        writeLoader(new File(projectDir, "neoforge"),
                "loader=neoforge\nallay_disabled=true\n", null);

        BuildResult result = run(":neoforge:tasks", "--group", "Allay", "--all");
        String out = result.getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"), out);

        // Narrow to the task-list body that `> Task :neoforge:tasks` emits.
        // The umbrella's lifecycle log (which configures `generateConstants`
        // for inheritance) prints during the configure phase and would
        // false-positive a plain `out.contains(taskName)` check. By scoping
        // to the body between the `> Task :neoforge:tasks` marker and the
        // next `> Task` / `BUILD SUCCESSFUL` boundary, the assertion catches
        // only the actually-registered tasks on the disabled child.
        String taskListBody = extractTaskListBody(out, ":neoforge:tasks");

        for (String allayTask : new String[]{
                "fetchVersionManifest", "fetchVersionMetadata", "fetchGameJars",
                "fetchAssetIndex", "fetchAssets", "resolveGameLibraries",
                "extractNatives", "cleanGameArtifacts",
                "runClient", "runServer", "runClientNoMod", "runServerNoMod",
                "generateConstants", "processAnnotations",
                "populateModResources", "generateRunConfigs",
                "updateInterfaceInjections"}) {
            // Match task names in their list-entry form: `name - description`
            // OR `name\n` (no description). Avoids the rare false positive
            // where one task name is a prefix of another (e.g.
            // `runClient` vs `runClientNoMod`).
            assertFalse(taskListBody.contains(allayTask + " -")
                            || taskListBody.contains(allayTask + "\n"),
                    "Disabled :neoforge child must not register '" + allayTask
                            + "' in its task list: " + taskListBody);
        }
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private static void writeLoader(File subprojectDir, String gradleProperties, String extraBuildScript)
            throws IOException {
        subprojectDir.mkdirs();
        write(new File(subprojectDir, "gradle.properties"), gradleProperties);
        String body = """
                plugins {
                    id("me.roundaround.allay")
                }
                """;
        if (extraBuildScript != null) {
            body += "\n" + extraBuildScript;
        }
        write(new File(subprojectDir, "build.gradle.kts"), body);
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    /**
     * Return the substring of Gradle output between the
     * {@code > Task :path:tasks} header and the next {@code > Task} /
     * {@code BUILD SUCCESSFUL} boundary — the body emitted by
     * {@code gradle tasks}. Used to isolate the task list from configure-
     * phase lifecycle logs that may incidentally mention task names.
     */
    private static String extractTaskListBody(String out, String taskPath) {
        String marker = "> Task " + taskPath;
        int start = out.indexOf(marker);
        if (start < 0) {
            return "";
        }
        start += marker.length();
        int nextTask = out.indexOf("> Task ", start);
        int buildEnd = out.indexOf("BUILD SUCCESSFUL", start);
        int end;
        if (nextTask < 0 && buildEnd < 0) {
            end = out.length();
        } else if (nextTask < 0) {
            end = buildEnd;
        } else if (buildEnd < 0) {
            end = nextTask;
        } else {
            end = Math.min(nextTask, buildEnd);
        }
        return out.substring(start, end);
    }
}
