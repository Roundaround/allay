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
 * Verifies AllayProperties resolves required + optional properties from
 * BOTH the root build's {@code gradle.properties} AND each subproject's
 * own {@code gradle.properties} file (per the property resolution order).
 *
 * <p>Multi-subproject library layouts (e.g. one Allay subproject per
 * (module × loader) pair) need per-subproject {@code mod_id} /
 * {@code loader_version}. {@code ProviderFactory.gradleProperty(name)}
 * alone only sees root + ~/.gradle + -P + env vars; the
 * {@link me.roundaround.allay.properties.SubprojectPropertyValueSource}
 * fallback closes the gap as a configuration-cache-friendly file
 * read.
 *
 * <p>Tests use {@code base.archivesName} (which {@code CompilationConfigurator}
 * sets from {@code properties.modId.get()}) and {@code project.version}
 * (set from {@code properties.fullVersion()}) to surface the resolved
 * properties — both are captured into local vals at config time so
 * {@code doLast} bodies don't violate the configuration cache by
 * accessing {@code project} during execution.
 */
class SubprojectPropertiesFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void rootOnlyPropertiesResolveAsBefore() throws IOException {
        // Single-project consumer with all properties at the root — pin
        // the existing behavior so the new fallback path doesn't break it.
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"root-only\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                tasks.register("printIds") {
                    val modId = base.archivesName.get()
                    val theVersion = project.version.toString()
                    doLast {
                        println("MOD_ID: " + modId)
                        println("VERSION: " + theVersion)
                    }
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=root-only
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        String out = run("printIds").getOutput();
        assertTrue(out.contains("MOD_ID: root-only"),
                "modId resolves from root gradle.properties: " + out);
        assertTrue(out.contains("VERSION: 0.1.0+26.1"),
                "fullVersion = modVersion+minecraftVersion: " + out);
    }

    @Test
    void subprojectOnlyPropertiesResolveViaValueSourceFallback() throws IOException {
        // Multi-subproject layout: root file carries SHARED properties only
        // (group_id, mod_version, minecraft_version). Each subproject's
        // gradle.properties carries the per-subproject identity (mod_id,
        // loader, loader_version). Without the SubprojectPropertyValueSource
        // fallback, AllayProperties.validateRequired() would fail with
        // "missing: mod_id, loader_version".
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "multi-loader"
                include(":fabric")
                include(":neoforge")
                """);
        write(new File(projectDir, "build.gradle.kts"), "");
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_version=0.1.0
                minecraft_version=26.1
                """);

        File fabric = new File(projectDir, "fabric");
        fabric.mkdirs();
        write(new File(fabric, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                tasks.register("printIds") {
                    val modId = base.archivesName.get()
                    val theVersion = project.version.toString()
                    doLast {
                        println("FABRIC_MOD_ID: " + modId)
                        println("FABRIC_VERSION: " + theVersion)
                    }
                }
                """);
        write(new File(fabric, "gradle.properties"), """
                mod_id=multi-loader-fabric
                loader=fabric
                loader_version=0.16.0
                """);

        File neoforge = new File(projectDir, "neoforge");
        neoforge.mkdirs();
        write(new File(neoforge, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                tasks.register("printIds") {
                    val modId = base.archivesName.get()
                    val theVersion = project.version.toString()
                    doLast {
                        println("NEOFORGE_MOD_ID: " + modId)
                        println("NEOFORGE_VERSION: " + theVersion)
                    }
                }
                """);
        write(new File(neoforge, "gradle.properties"), """
                mod_id=multi-loader-neoforge
                loader=neoforge
                loader_version=21.0.0
                """);

        String out = run(":fabric:printIds", ":neoforge:printIds").getOutput();
        assertTrue(out.contains("FABRIC_MOD_ID: multi-loader-fabric"),
                "Fabric subproject resolves its own mod_id: " + out);
        assertTrue(out.contains("FABRIC_VERSION: 0.1.0+26.1"),
                "Fabric subproject inherits mod_version + minecraft_version from root: " + out);
        assertTrue(out.contains("NEOFORGE_MOD_ID: multi-loader-neoforge"),
                "NeoForge subproject resolves its own mod_id: " + out);
        assertTrue(out.contains("NEOFORGE_VERSION: 0.1.0+26.1"),
                "NeoForge subproject inherits the same shared values: " + out);
    }

    @Test
    void subprojectOverridesRootForSameKey() throws IOException {
        // Both root + subproject set mod_id. Subproject (more specific) wins —
        // matches Gradle's own findProperty resolution intuition.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "override-test"
                include(":sub")
                """);
        write(new File(projectDir, "build.gradle.kts"), "");
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=root-value
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        File sub = new File(projectDir, "sub");
        sub.mkdirs();
        write(new File(sub, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                tasks.register("printIds") {
                    val modId = base.archivesName.get()
                    doLast { println("SUB_MOD_ID: " + modId) }
                }
                """);
        write(new File(sub, "gradle.properties"), """
                mod_id=sub-value
                """);

        String out = run(":sub:printIds").getOutput();
        assertTrue(out.contains("SUB_MOD_ID: sub-value"),
                "Subproject value wins over root for the same key: " + out);
    }

    @Test
    void subprojectGradlePropertiesFileEditInvalidatesConfigCache() throws IOException {
        // Configuration-cache discipline: changing the subproject's
        // gradle.properties between builds must invalidate the CC entry.
        // SubprojectPropertyValueSource registers the file as a fingerprinted
        // build input; this test pins that contract.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "cc-invalidation"
                include(":sub")
                """);
        write(new File(projectDir, "build.gradle.kts"), "");
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_version=0.1.0
                minecraft_version=26.1
                """);

        File sub = new File(projectDir, "sub");
        sub.mkdirs();
        write(new File(sub, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                tasks.register("printIds") {
                    val modId = base.archivesName.get()
                    doLast { println("MOD_ID: " + modId) }
                }
                """);
        File subProps = new File(sub, "gradle.properties");
        write(subProps, """
                mod_id=initial
                loader=fabric
                loader_version=0.16.0
                """);

        String firstOut = run(":sub:printIds", "--configuration-cache").getOutput();
        assertTrue(firstOut.contains("MOD_ID: initial"),
                "First run uses initial value: " + firstOut);

        // Edit the subproject's gradle.properties + re-run.
        write(subProps, """
                mod_id=edited
                loader=fabric
                loader_version=0.16.0
                """);
        String secondOut = run(":sub:printIds", "--configuration-cache").getOutput();
        assertTrue(secondOut.contains("MOD_ID: edited"),
                "Second run picks up the edited value: " + secondOut);
        assertTrue(secondOut.contains("Calculating task graph")
                        || secondOut.contains("configuration cache cannot be reused"),
                "CC invalidated by the subproject gradle.properties edit: " + secondOut);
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
