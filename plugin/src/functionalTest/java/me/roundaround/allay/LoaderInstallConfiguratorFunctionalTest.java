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
 * AL-047 Phase A: configurator registration semantics for the
 * production-install opt-in path. Verifies:
 * <ul>
 *   <li>The {@code installProductionLoaderClient} task is registered on
 *       NeoForge / Forge subprojects when
 *       {@code allay_use_production_install=true}.</li>
 *   <li>The task is NOT registered on the same loader subprojects when
 *       the flag is absent / false (AL-046 stays the default).</li>
 *   <li>The task is NOT registered on Fabric / Quilt even with the flag
 *       on (no installer step exists for those loaders).</li>
 * </ul>
 *
 * <p>Doesn't actually execute the task — that would require resolving
 * the installer jar from each loader's Maven repo, downloading
 * Mojang's client jar, and running the installer end-to-end. The
 * end-to-end path lives in {@code scripts/maintainer-smoke.md} (same
 * model AL-046's network-dependent tasks use).
 */
class LoaderInstallConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void taskRegisteredOnNeoForgeWhenOptedIn() throws IOException {
        writeBuild("", neoForgeProps(true));
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("installProductionLoaderClient"),
                "installProductionLoaderClient registered on NeoForge with opt-in: " + out);
    }

    @Test
    void taskRegisteredOnForgeWhenOptedIn() throws IOException {
        writeBuild("", forgeProps(true));
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("installProductionLoaderClient"),
                "installProductionLoaderClient registered on Forge with opt-in: " + out);
    }

    @Test
    void taskNotRegisteredOnNeoForgeWithoutOptIn() throws IOException {
        // Default — allay_use_production_install absent, AL-046 path stays primary.
        writeBuild("", neoForgeProps(false));
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertFalse(out.contains("installProductionLoaderClient"),
                "installProductionLoaderClient absent without opt-in: " + out);
    }

    @Test
    void taskNotRegisteredOnFabricEvenWithOptIn() throws IOException {
        // Fabric / Quilt have no installer; the configurator returns early
        // even when the flag is true, so the task name is absent.
        writeBuild("", fabricProps(true));
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertFalse(out.contains("installProductionLoaderClient"),
                "installProductionLoaderClient absent on Fabric: " + out);
    }

    @Test
    void taskUsesPerGradleUserHomeCachePath() throws IOException {
        // Validate the install dir lives under <gradleUserHome>/caches/allay/loader-install/
        // — the AL-047 spec'd cache root, shared across consumer projects on
        // the same (loader, loaderVer, mcVer) triple.
        writeBuild("""
                tasks.register("printInstallDir") {
                    val install = tasks.named<me.roundaround.allay.install.InstallLoaderHeadlessTask>("installProductionLoaderClient")
                    doLast { println("INSTALL_DIR: " + install.get().installDirectory.get().asFile.absolutePath) }
                }
                """, neoForgeProps(true));
        String out = run("printInstallDir").getOutput();
        assertTrue(out.contains("caches/allay/loader-install/neoforge/")
                        || out.contains("caches\\allay\\loader-install\\neoforge\\"),
                "Install dir under per-user cache, keyed by loader id: " + out);
        // (loaderVer + mcVer) suffix also present
        assertTrue(out.contains("-mc26.1"),
                "Install dir suffixed with -mc<mcVer>: " + out);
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

    private static String fabricProps(boolean optIn) {
        return "loader=fabric\nloader_version=0.16.0\n"
                + (optIn ? "allay_use_production_install=true\n" : "");
    }

    private static String neoForgeProps(boolean optIn) {
        return "loader=neoforge\nloader_version=26.1.2.41-beta\n"
                + (optIn ? "allay_use_production_install=true\n" : "");
    }

    private static String forgeProps(boolean optIn) {
        return "loader=forge\nloader_version=62.0.9\nloader_mc_segment=26.1\n"
                + (optIn ? "allay_use_production_install=true\n" : "");
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
