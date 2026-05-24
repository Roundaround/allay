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
 * Configurator registration semantics for the production-install pipeline.
 * Verifies the {@code installProductionLoaderClient} + {@code parseLaunchProfile}
 * pair registers on every supported loader — Fabric, NeoForge, Forge —
 * after the Fabric unification routed runClient through the same install +
 * parseLaunchProfile + configureFromLaunchProfile chain as the FML loaders.
 *
 * <p>Doesn't execute the tasks — that requires network access to Mojang
 * + the loader Maven. End-to-end coverage lives in
 * {@code scripts/maintainer-smoke.md}.
 */
class LoaderInstallConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void tasksRegisteredOnNeoForge() throws IOException {
        writeBuild("", neoForgeProps());
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("installProductionLoaderClient"),
                "installProductionLoaderClient registered on NeoForge: " + out);
        assertTrue(out.contains("parseLaunchProfile"),
                "parseLaunchProfile registered on NeoForge: " + out);
    }

    @Test
    void tasksRegisteredOnForge() throws IOException {
        writeBuild("", forgeProps());
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("installProductionLoaderClient"),
                "installProductionLoaderClient registered on Forge: " + out);
        assertTrue(out.contains("parseLaunchProfile"),
                "parseLaunchProfile registered on Forge: " + out);
    }

    @Test
    void tasksRegisteredOnFabric() throws IOException {
        // The Fabric unification routes runClient through the same
        // production-install pipeline NeoForge / Forge use — Fabric's
        // installer drops sponge-mixin / ASM / mixinextras / intermediary
        // libraries under the launch profile, and parseLaunchProfile
        // surfaces them on compileClasspath + runtimeClasspath. The pair
        // therefore registers on Fabric subprojects too.
        writeBuild("", fabricProps());
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("installProductionLoaderClient"),
                "installProductionLoaderClient registered on Fabric: " + out);
        assertTrue(out.contains("parseLaunchProfile"),
                "parseLaunchProfile registered on Fabric: " + out);
    }

    @Test
    void installDirectoryFollowsCacheConvention() throws IOException {
        writeBuild("""
                tasks.register("printInstallDir") {
                    val install = tasks.named<me.roundaround.allay.install.InstallLoaderHeadlessTask>("installProductionLoaderClient")
                    doLast { println("INSTALL_DIR: " + install.get().installDirectory.get().asFile.absolutePath) }
                }
                """, neoForgeProps());
        String out = run("printInstallDir").getOutput();
        assertTrue(out.contains("caches/allay/loader-install/neoforge/")
                        || out.contains("caches\\allay\\loader-install\\neoforge\\"),
                "Install dir under per-user cache, keyed by loader id: " + out);
        assertTrue(out.contains("-mc26.1"),
                "Install dir suffixed with -mc<mcVer>: " + out);
    }

    @Test
    void parseTaskWritesUnderProjectAllayCache() throws IOException {
        writeBuild("""
                tasks.register("printParseOutputs") {
                    val parse = tasks.named<me.roundaround.allay.install.ParseLaunchProfileTask>("parseLaunchProfile")
                    doLast {
                        println("MANIFEST: " + parse.get().manifestFile.get().asFile.absolutePath)
                        println("CLASSPATH: " + parse.get().classpathFile.get().asFile.absolutePath)
                    }
                }
                """, neoForgeProps());
        String out = run("printParseOutputs").getOutput();
        assertTrue(out.contains(".gradle/allay/install/launch-profile.json")
                        || out.contains(".gradle\\allay\\install\\launch-profile.json"),
                "Manifest output under .gradle/allay/install/: " + out);
        assertTrue(out.contains(".gradle/allay/install/launch-classpath.txt")
                        || out.contains(".gradle\\allay\\install\\launch-classpath.txt"),
                "Classpath output under .gradle/allay/install/: " + out);
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private void writeBuild(String extraScript, String extraProps) throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-loader-install-test\"\n");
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
                """ + extraProps);
    }

    private static String fabricProps() {
        return "loader=fabric\nloader_version=0.16.0\n";
    }

    private static String neoForgeProps() {
        return "loader=neoforge\nloader_version=26.1.2.41-beta\n";
    }

    private static String forgeProps() {
        return "loader=forge\nloader_version=62.0.9\nloader_mc_segment=26.1\n";
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
