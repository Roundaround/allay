package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wiring-only coverage for {@code genGameSources} and
 * {@code genPatchedGameSources}. Doesn't actually invoke
 * Vineflower (that would need a real client.jar download and pull
 * Maven Central in); only verifies the task graph is shaped correctly
 * and the hoist / per-project split matches what
 * {@link me.roundaround.allay.config.SourcesConfigurator} promises.
 */
class SourcesConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void singleProjectRegistersBothTasksUnderAllayGroup() throws IOException {
        writeBuild();
        BuildResult result = run("tasks", "--all");
        String out = result.getOutput();

        assertTrue(out.contains("genGameSources"),
                "genGameSources registered by Allay: " + out);
        assertTrue(out.contains("genPatchedGameSources"),
                "genPatchedGameSources registered by Allay: " + out);
    }

    @Test
    void genGameSourcesIsHoistedOntoTheRootProject() throws IOException {
        // genGameSources lives on root (shared decompile output across
        // sibling subprojects); genPatchedGameSources lives per-applying
        // project (its plan derives from this project's source tree).
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "allay-sources-test"
                include("fabric", "neoforge", "forge")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
        for (String loader : new String[]{"fabric", "neoforge", "forge"}) {
            File loaderDir = new File(projectDir, loader);
            assertTrue(loaderDir.mkdirs() || loaderDir.isDirectory());
            write(new File(loaderDir, "build.gradle.kts"), """
                    plugins { id("me.roundaround.allay") }
                    """);
            write(new File(loaderDir, "gradle.properties"), "loader=" + loader + "\n");
        }
        write(new File(projectDir, "build.gradle.kts"), """
                plugins { id("me.roundaround.allay") }

                tasks.register("countSourceTasks") {
                    val prefixes = listOf("genGameSources", "genPatchedGameSources")
                    val rootHits = prefixes.flatMap { prefix ->
                        rootProject.tasks.names.filter {
                            it == prefix || it.startsWith(prefix + "_v")
                                    || it.startsWith(prefix + "Neoform")
                                    || it.startsWith(prefix + "Vanilla")
                                    || it.startsWith(prefix + "Fabric")
                        }
                    }
                    val subHits = subprojects.flatMap { sub ->
                        prefixes.flatMap { prefix ->
                            sub.tasks.names.filter {
                                it == prefix || it.startsWith(prefix + "_v")
                            }.map { sub.path + ":" + it }
                        }
                    }
                    doLast {
                        rootHits.forEach { println("ROOT_TASK: " + it) }
                        subHits.forEach { println("SUB_TASK: " + it) }
                    }
                }
                """);

        BuildResult result = run("countSourceTasks");
        String out = result.getOutput();

        // genGameSources{Profile} lives only on root. A multi-loader
        // build registers one task per decompile profile (Fabric for
        // Fabric, Neoform for NeoForge, Vanilla for Forge + the no-loader
        // root).
        assertTrue(out.contains("ROOT_TASK: genGameSources"),
                "genGameSources{Profile} hoisted onto root: " + out);
        // genPatchedGameSources lives on every applying project — three
        // loader subprojects and the root project itself (which also
        // applies the plugin to host the hoisted tasks).
        long perProjectHits = out.lines().filter(l -> l.contains("genPatchedGameSources")).count();
        assertTrue(perProjectHits >= 3,
                "genPatchedGameSources registered on every applying project: " + out);
    }

    @Test
    void everyDecompileProfileGetsALinemapAndASourcesLinkTaskOnRoot() throws IOException {
        // The line-mapped jar and the IDE's runtime-side sources are per decompile
        // profile (NEOFORM and VANILLA decompile the same joined jar differently),
        // hoisted next to genGameSources{Profile}; genPatchedGameSources pulls both in.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "allay-sources-test"
                include("fabric", "neoforge", "forge")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
        for (String loader : new String[]{"fabric", "neoforge", "forge"}) {
            File loaderDir = new File(projectDir, loader);
            assertTrue(loaderDir.mkdirs() || loaderDir.isDirectory());
            write(new File(loaderDir, "build.gradle.kts"), """
                    plugins { id("me.roundaround.allay") }
                    """);
            write(new File(loaderDir, "gradle.properties"), "loader=" + loader + "\n");
        }
        write(new File(projectDir, "build.gradle.kts"), """
                plugins { id("me.roundaround.allay") }

                tasks.register("listLinemapTasks") {
                    val names = rootProject.tasks.names.filter {
                        it.startsWith("linemapGameJar") || it.startsWith("linkGameSources")
                    }
                    val deps = subprojects.map { sub ->
                        sub.path + " -> " + sub.tasks.getByName("genPatchedGameSources")
                                .taskDependencies.getDependencies(null).map { it.name }.sorted()
                    }
                    doLast {
                        names.forEach { println("ROOT_TASK: " + it) }
                        deps.forEach { println("PATCHED_DEPS: " + it) }
                    }
                }
                """);

        BuildResult result = run("listLinemapTasks");
        String out = result.getOutput();

        for (String profile : new String[]{"Fabric", "Neoform", "Vanilla"}) {
            assertTrue(out.contains("ROOT_TASK: linemapGameJar" + profile),
                    "linemapGameJar" + profile + " hoisted onto root: " + out);
            assertTrue(out.contains("ROOT_TASK: linkGameSources" + profile),
                    "linkGameSources" + profile + " hoisted onto root: " + out);
        }
        assertTrue(out.contains("PATCHED_DEPS: :neoforge -> ")
                        && out.lines().anyMatch(l -> l.startsWith("PATCHED_DEPS: :neoforge")
                        && l.contains("linemapGameJarNeoform") && l.contains("linkGameSourcesNeoform")),
                "NeoForge genPatchedGameSources depends on its profile's linemap + link: " + out);
        assertTrue(out.lines().anyMatch(l -> l.startsWith("PATCHED_DEPS: :forge")
                        && l.contains("linemapGameJarVanilla") && l.contains("linkGameSourcesVanilla")),
                "Forge genPatchedGameSources depends on its profile's linemap + link: " + out);
    }

    @Test
    void vineflowerConfigurationIsRegisteredOnRootProject() throws IOException {
        // `loader` defaults to fabric, and Fabric decompiles its own
        // stitch-merged jar under the FABRIC profile — plain Vineflower,
        // no plugin pack (only NEOFORM pulls one).
        writeBuild("""
                tasks.register("describeVineflowerConfig") {
                    val configs = configurations
                    val repos = repositories
                    doLast {
                        val vf = configs.findByName("vineflowerFabric")
                        println("VINEFLOWER_CONFIG: " + (vf?.name ?: "<absent>"))
                        println("DEP_COUNT: " + (vf?.dependencies?.size ?: 0))
                        val repoNames = repos.map { it.name }
                        println("HAS_VF_REPO: " + repoNames.contains("AllayVineflower"))
                    }
                }
                """);

        BuildResult result = run("describeVineflowerConfig");
        String out = result.getOutput();
        assertTrue(out.contains("VINEFLOWER_CONFIG: vineflowerFabric"),
                "vineflowerFabric configuration registered: " + out);
        // FABRIC profile: Vineflower only, no plugin pack.
        assertTrue(out.contains("DEP_COUNT: 1"),
                "Vineflower dep declared (no plugin pack): " + out);
        assertTrue(out.contains("HAS_VF_REPO: true"),
                "AllayVineflower repo registered: " + out);
    }

    @Test
    void patchedSourcesOutputFollowsLoomConvention() throws IOException {
        // Output keeps Loom's `<jarbase>-sources.jar` suffix, but lives in the
        // per-project local Maven repo next to the patched bytecode JAR it
        // documents — that layout is what lets IntelliJ resolve the sources
        // during sync instead of needing "Choose Sources..." at all.
        writeBuild("""
                tasks.register("printPatchedOutput") {
                    val provider = tasks.named("genPatchedGameSources",
                        me.roundaround.allay.sources.GenPatchedGameSourcesTask::class.java)
                    doLast {
                        println("OUTPUT: " + provider.get().patchedSourcesJar.get().asFile.absolutePath)
                    }
                }
                """);

        BuildResult result = run("printPatchedOutput");
        String out = result.getOutput();
        assertTrue(out.contains(".gradle" + File.separator + "allay" + File.separator
                        + "game" + File.separator + "repo" + File.separator + "allay"
                        + File.separator + "minecraft" + File.separator
                        + "patched-client-fabric" + File.separator + "26.1"
                        + File.separator + "patched-client-fabric-26.1-sources.jar"),
                "patched output beside the patched bytecode JAR in the per-project"
                        + " Maven repo layout, with Loom's -sources.jar suffix: " + out);
    }

    @Test
    void classTweakerSourceIsAutoDetected() throws IOException {
        writeBuild("""
                tasks.register("printTweakerWiring") {
                    val provider = tasks.named("genPatchedGameSources",
                        me.roundaround.allay.sources.GenPatchedGameSourcesTask::class.java)
                    doLast {
                        // afterEvaluate has already run by doLast time —
                        // SourcesConfigurator's class-tweaker-detection
                        // afterEvaluate populated the property if present.
                        println("TWEAKER_PRESENT: " + provider.get().classTweakerSource.isPresent)
                        if (provider.get().classTweakerSource.isPresent) {
                            println("TWEAKER_PATH: " +
                                provider.get().classTweakerSource.get().asFile.absolutePath)
                        }
                    }
                }
                """);

        // Author a class tweaker file at the conventional path.
        File resourcesDir = new File(projectDir, "src/main/resources");
        assertTrue(resourcesDir.mkdirs() || resourcesDir.isDirectory());
        write(new File(resourcesDir, "testmod.classtweaker"), """
                classTweaker v1 official
                accessible class net/minecraft/world/entity/Entity
                """);

        BuildResult result = run("printTweakerWiring");
        String out = result.getOutput();
        assertTrue(out.contains("TWEAKER_PRESENT: true"),
                "class tweaker auto-detected: " + out);
        assertTrue(out.contains("testmod.classtweaker"),
                "located at the conventional path: " + out);
    }

    @Test
    void classTweakerAbsentLeavesPropertyUnset() throws IOException {
        writeBuild("""
                tasks.register("printTweakerWiring") {
                    val provider = tasks.named("genPatchedGameSources",
                        me.roundaround.allay.sources.GenPatchedGameSourcesTask::class.java)
                    doLast {
                        println("TWEAKER_PRESENT: " + provider.get().classTweakerSource.isPresent)
                    }
                }
                """);

        BuildResult result = run("printTweakerWiring");
        String out = result.getOutput();
        assertTrue(out.contains("TWEAKER_PRESENT: false"),
                "no class tweaker found, property left unset: " + out);
    }

    @Test
    void patchedSourcesScanOnlyUserAuthoredSourceDirs() throws IOException {
        // Listing generateConstants' outputs (the loader's own and the umbrella's
        // constants-common) made `allaySetup build` fail Gradle's implicit-dependency check.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "allay-sources-test"
                include("fabric", "neoforge", "forge")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
        for (String loader : new String[]{"fabric", "neoforge", "forge"}) {
            File loaderDir = new File(projectDir, loader);
            assertTrue(loaderDir.mkdirs() || loaderDir.isDirectory());
            write(new File(loaderDir, "build.gradle.kts"), """
                    plugins { id("me.roundaround.allay") }
                    """);
            write(new File(loaderDir, "gradle.properties"), "loader=" + loader + "\n");
        }
        write(new File(projectDir, "build.gradle.kts"), """
                plugins { id("me.roundaround.allay") }

                tasks.register("printPatchedSourceRoots") {
                    val task = project(":fabric").tasks.getByName("genPatchedGameSources")
                            as me.roundaround.allay.sources.GenPatchedGameSourcesTask
                    doLast {
                        task.sourceRoots.files.forEach { println("SOURCE_ROOT: " + it.absolutePath) }
                    }
                }
                """);

        BuildResult result = run("printPatchedSourceRoots");
        String out = result.getOutput();
        String userRoot = String.join(File.separator, "fabric", "src", "main", "java");
        String generated = String.join(File.separator, "generated", "sources", "java", "constants");
        assertTrue(out.lines().anyMatch(l -> l.startsWith("SOURCE_ROOT: ") && l.endsWith(userRoot)),
                "the loader's own src/main/java is scanned: " + out);
        assertFalse(out.lines().anyMatch(l -> l.startsWith("SOURCE_ROOT: ") && l.contains(generated)),
                "generated constants dirs are not inputs: " + out);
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
                "rootProject.name = \"allay-sources-test\"\n");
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
