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
 * Wiring-only coverage for {@code patchGameJarForInjection}. Does not actually run the patcher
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
        BuildResult result = run("tasks", "--all");
        assertTrue(result.getOutput().contains("patchGameJarForInjection"),
                "patchGameJarForInjection registered by Allay: " + result.getOutput());
    }

    @Test
    void patchedJarPathFollowsLoomSiblingConvention() throws IOException {
        // GameSourceAttachConfigurator runs after PatchGameJarConfigurator and
        // re-points patchedJar at the synthetic local-Maven repo layout so
        // IntelliJ can attach the matching -sources.jar. The patched bytecode
        // JAR therefore lands at the loader-qualified Maven coordinate
        // allay.minecraft:patched-client-fabric:{version} under
        // .gradle/allay/game/repo, a true sibling of the sources JAR.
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
        String expected = String.join(File.separator,
                ".gradle", "allay", "game", "repo",
                "allay", "minecraft", "patched-client-fabric", "26.1",
                "patched-client-fabric-26.1.jar");
        assertTrue(out.contains(expected),
                "patched JAR lands at the synthetic-repo coordinate "
                        + "allay.minecraft:patched-client-fabric:26.1: " + out);
    }

    @Test
    void compileOnlyAndRuntimeOnlyClasspathsSplitClientJar() throws IOException {
        // The Loom-style split: compileOnly gets the patched JAR via the
        // synthetic-repo module coordinate allay.minecraft:patched-client-fabric
        // (declared by GameSourceAttachConfigurator so IntelliJ can attach
        // sources), runtimeOnly gets the raw joined JAR (joined.jar from the
        // per-Gradle-user-home game cache, output of mergeMinecraftJars).
        //
        // The compileOnly contribution is now a *module* dependency (a GAV),
        // not a FileCollectionDependency, so probe its coordinates directly
        // rather than walking resolved files (the synthetic JAR doesn't exist
        // until patchGameJarForInjection runs). The runtimeOnly contribution
        // is still a FileCollectionDependency backed by a TaskProvider chain,
        // so its static path resolves at probe time without task execution.
        writeBuild("""
                tasks.register("describeClasspaths") {
                    val configs = configurations
                    doLast {
                        // doLast runs after project evaluation, so the
                        // GameSourceAttachConfigurator + GameArtifactConfigurator
                        // hooks have declared their deps already.
                        val compileOnly = configs.getByName("compileOnly")
                        val runtimeOnly = configs.getByName("runtimeOnly")
                        // Patched-client module dep — print its coordinates.
                        compileOnly.dependencies.forEach { dep ->
                            println("COMPILE_ONLY_GAV: " + dep.group + ":" + dep.name + ":" + dep.version)
                        }
                        // runtimeOnly raw-MC FileCollectionDependency. The
                        // launchClasspath entry (added when Fabric / NeoForge /
                        // Forge route through the production install pipeline)
                        // is backed by parseLaunchProfile.flatMap(...), which
                        // adds a "task must have completed" lock that fires on
                        // this resolution path. Skip those entries silently —
                        // the assertion below checks for the joined-JAR
                        // contribution, backed by a fileValue-set property that
                        // resolves at probe time without task completion.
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

        // compileOnly must carry the patched-client synthetic-repo coordinate
        // (declared by GameSourceAttachConfigurator).
        assertTrue(out.lines()
                        .anyMatch(l -> l.equals(
                                "COMPILE_ONLY_GAV: allay.minecraft:patched-client-fabric:26.1")),
                "compileOnly carries the patched-client module dependency: " + out);

        // runtimeOnly must include Fabric's raw stitch-merged JAR (from the
        // shared game cache, under caches/allay/game/versions) — the same jar
        // the compile patch, decompile and runClient use.
        assertTrue(out.lines()
                        .filter(l -> l.startsWith("RUNTIME_ONLY:"))
                        .anyMatch(l -> l.contains("caches" + File.separator + "allay"
                                + File.separator + "game" + File.separator + "versions")
                                && l.endsWith("joined-fabric.jar")),
                "runtimeOnly carries the raw shared-cache stitch-merged JAR: " + out);

        // Cross-contamination: the patched JAR's synthetic-repo path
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
