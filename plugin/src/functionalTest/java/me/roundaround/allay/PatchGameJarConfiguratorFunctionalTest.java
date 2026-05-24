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
 * Wiring-only coverage for AL-015. Does not actually run the patcher
 * (would need a real Mojang JAR + network access); only verifies the
 * task is registered, points at the expected per-project output path,
 * and that `compileOnly` carries the patched JAR while `runtimeOnly`
 * carries the raw JAR (Loom-style split).
 */
class PatchGameJarConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void taskRegisteredUnderAllayGroup() throws IOException {
        writeBuild();
        BuildResult result = run("tasks", "--group", "Allay", "--all");
        assertTrue(result.getOutput().contains("patchGameJarForInjection"),
                "patchGameJarForInjection surfaced under Allay group: " + result.getOutput());
    }

    @Test
    void patchedJarPathFollowsLoomSiblingConvention() throws IOException {
        // SPEC §5.19: output sits at .gradle/allay/game/versions/{version}/client.jar
        // — a true sibling of AL-012's client-sources.jar at the same path. The
        // compile-classpath JAR + the IDE sources JAR end up in the same
        // directory, matching Loom's strict layout.
        writeBuild("""
                tasks.register("printPatchOutput") {
                    val provider = tasks.named("patchGameJarForInjection",
                        me.roundaround.allay.gamepatch.PatchGameJarForInjectionTask::class.java)
                    doLast {
                        println("OUTPUT: " + provider.get().patchedJar.get().asFile.absolutePath)
                    }
                }
                """);

        BuildResult result = run("printPatchOutput");
        String out = result.getOutput();
        assertTrue(out.contains(".gradle" + File.separator + "allay" + File.separator
                        + "game" + File.separator + "versions" + File.separator
                        + "26.1" + File.separator + "client.jar"),
                "output under .gradle/allay/game/versions/{version}/client.jar: " + out);
    }

    @Test
    void compileOnlyAndRuntimeOnlyClasspathsSplitClientJar() throws IOException {
        // The Loom-style split: compileOnly gets the patched JAR
        // (.gradle/allay/.../client.jar from patchGameJarForInjection),
        // runtimeOnly gets the raw JAR (from the per-Gradle-user-home
        // game cache, output of fetchGameJars). Probing
        // `.resolve()` here would force the network fetch — instead
        // inspect the declared dependency file collections, which only
        // walk the TaskProvider chains for their declared paths.
        writeBuild("""
                tasks.register("describeClasspaths") {
                    val configs = configurations
                    doLast {
                        // doLast runs after project evaluation, so the
                        // PatchGameJarConfigurator + GameArtifactConfigurator
                        // afterEvaluate hooks have populated their direct
                        // FileCollection deps already. Iterate the dependencies
                        // for their static paths — the TaskProvider chains
                        // resolve to paths set via fileValue(...) at apply time,
                        // no task execution needed.
                        //
                        // The launchClasspath FileCollectionDependency (added
                        // by GameArtifactConfigurator when Fabric / NeoForge /
                        // Forge route through the production install pipeline)
                        // is backed by parseLaunchProfile.flatMap(...), which
                        // adds a "task must have completed" lock that fires on
                        // this resolution path because describeClasspaths
                        // doesn't depend on parseLaunchProfile. Skip those
                        // entries silently — the assertions below check for
                        // the PatchGameJar + raw-MC contributions, both of
                        // which are backed by fileValue-set properties and
                        // resolve at probe time without task completion.
                        val compileOnly = configs.getByName("compileOnly")
                        val runtimeOnly = configs.getByName("runtimeOnly")
                        compileOnly.dependencies.withType(FileCollectionDependency::class.java)
                            .forEach { dep ->
                                try {
                                    dep.files.files.forEach { println("COMPILE_ONLY: " + it.absolutePath) }
                                } catch (e: Exception) {
                                    // Un-resolvable at probe time — see comment above.
                                }
                            }
                        runtimeOnly.dependencies.withType(FileCollectionDependency::class.java)
                            .forEach { dep ->
                                try {
                                    dep.files.files.forEach { println("RUNTIME_ONLY: " + it.absolutePath) }
                                } catch (e: Exception) {
                                    // Un-resolvable at probe time — see comment above.
                                }
                            }
                    }
                }
                """);

        BuildResult result = run("describeClasspaths");
        String out = result.getOutput();

        // compileOnly must include the per-project patched client JAR
        // (from PatchGameJarConfigurator's direct add).
        assertTrue(out.lines()
                        .filter(l -> l.startsWith("COMPILE_ONLY:"))
                        .anyMatch(l -> l.contains(".gradle" + File.separator + "allay" + File.separator
                                + "game" + File.separator + "versions") && l.endsWith("client.jar")),
                "compileOnly carries the patched JAR: " + out);

        // runtimeOnly must include the raw client JAR (from
        // GameArtifactConfigurator's direct add, under gameCache).
        assertTrue(out.lines()
                        .filter(l -> l.startsWith("RUNTIME_ONLY:"))
                        .anyMatch(l -> l.contains("caches" + File.separator + "allay"
                                + File.separator + "game" + File.separator + "versions")
                                && l.endsWith("client.jar")),
                "runtimeOnly carries the raw shared-cache JAR: " + out);

        // Cross-contamination: the patched JAR's .gradle/allay path
        // must NOT appear on runtimeOnly.
        assertFalse(out.lines()
                        .filter(l -> l.startsWith("RUNTIME_ONLY:"))
                        .anyMatch(l -> l.contains(File.separator + ".gradle" + File.separator
                                + "allay" + File.separator + "game")),
                "runtimeOnly does NOT carry the patched JAR: " + out);
    }

    @Test
    void classTweakerSourceIsAutoDetected() throws IOException {
        writeBuild("""
                tasks.register("printTweakerWiring") {
                    val provider = tasks.named("patchGameJarForInjection",
                        me.roundaround.allay.gamepatch.PatchGameJarForInjectionTask::class.java)
                    doLast {
                        println("TWEAKER_PRESENT: " + provider.get().classTweakerSource.isPresent)
                        if (provider.get().classTweakerSource.isPresent) {
                            println("TWEAKER_PATH: " +
                                provider.get().classTweakerSource.get().asFile.absolutePath)
                        }
                    }
                }
                """);
        File resourcesDir = new File(projectDir, "src/main/resources");
        assertTrue(resourcesDir.mkdirs() || resourcesDir.isDirectory());
        write(new File(resourcesDir, "testmod.classtweaker"), """
                classTweaker v1 official
                accessible class net/minecraft/world/entity/Entity
                """);

        BuildResult result = run("printTweakerWiring");
        assertTrue(result.getOutput().contains("TWEAKER_PRESENT: true"),
                "class tweaker auto-detected: " + result.getOutput());
        assertTrue(result.getOutput().contains("testmod.classtweaker"),
                "located at conventional path: " + result.getOutput());
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private void writeBuild() throws IOException {
        writeBuild("");
    }

    private void writeBuild(String extraScript) throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-patch-test\"\n");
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
}
