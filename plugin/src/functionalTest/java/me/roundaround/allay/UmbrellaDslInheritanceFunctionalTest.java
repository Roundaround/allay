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
 * AL-001 DSL hoist. Pins the contract that an umbrella project's
 * {@code allay { … }} block flows into every loader subproject's
 * extension via {@link org.gradle.api.provider.Property#convention}
 * wiring.
 *
 * <p>"Umbrella mode" is detected automatically when the root project
 * (a) has no {@code loader_version} property AND (b) has at least one
 * Gradle subproject. In umbrella mode the plugin registers {@code allay {}}
 * + the bootstrap task, then short-circuits past the
 * compile/run/publish configurator chain (validation is skipped — see
 * {@link AllayPlugin#isUmbrellaProject}).
 *
 * <p>Tests echo the configured values via {@code tasks.register("printDsl") {
 * doLast { … } }} blocks that capture the values to locals at config
 * time, so {@code doLast} bodies don't violate the configuration cache
 * by accessing {@code project}/extensions during execution.
 */
class UmbrellaDslInheritanceFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void umbrellaAllayBlockFlowsIntoEverySubproject() throws IOException {
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "umbrella-inheritance"
                include(":fabric")
                include(":neoforge")
                """);
        // Root gradle.properties carries the shared identity (AL-001 property
        // hoist). loader_version is INTENTIONALLY absent on root — that, plus
        // the include() calls above, is what flips the root into umbrella mode.
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=umbrella-inheritance
                mod_version=0.1.0
                minecraft_version=26.1
                """);
        // Umbrella's allay {} block: shared modrinth.projectId + release.versionType +
        // library.version + release.sourcesJar. None of these are re-declared on
        // either loader subproject below.
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    library {
                        version = "5.0.0"
                        perLoader = true
                    }
                    modrinth {
                        projectId = "umbrella-mod-slug"
                    }
                    release {
                        versionType = "beta"
                        sourcesJar = true
                    }
                }
                """);

        File fabric = new File(projectDir, "fabric");
        fabric.mkdirs();
        write(new File(fabric, "gradle.properties"), """
                loader=fabric
                loader_version=0.16.0
                """);
        write(new File(fabric, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                // Intentionally NO allay {} block on Fabric — every value below
                // should come from the umbrella's inheritance.
                tasks.register("printDsl") {
                    val ext = project.extensions.getByType(me.roundaround.allay.dsl.AllayExtension::class.java)
                    val libVersion = ext.library.version.get()
                    val perLoader = ext.library.perLoader.get()
                    val modrinthId = ext.modrinth.projectId.get()
                    val versionType = ext.release.versionType.get()
                    val sourcesJar = ext.release.sourcesJar.get()
                    doLast {
                        println("FABRIC_LIB_VERSION: " + libVersion)
                        println("FABRIC_PER_LOADER: " + perLoader)
                        println("FABRIC_MODRINTH_ID: " + modrinthId)
                        println("FABRIC_VERSION_TYPE: " + versionType)
                        println("FABRIC_SOURCES_JAR: " + sourcesJar)
                    }
                }
                """);

        File neoforge = new File(projectDir, "neoforge");
        neoforge.mkdirs();
        write(new File(neoforge, "gradle.properties"), """
                loader=neoforge
                loader_version=26.1.2.41-beta
                """);
        write(new File(neoforge, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                // NeoForge mirrors Fabric — same inheritance, no local overrides.
                tasks.register("printDsl") {
                    val ext = project.extensions.getByType(me.roundaround.allay.dsl.AllayExtension::class.java)
                    val libVersion = ext.library.version.get()
                    val modrinthId = ext.modrinth.projectId.get()
                    val versionType = ext.release.versionType.get()
                    doLast {
                        println("NEOFORGE_LIB_VERSION: " + libVersion)
                        println("NEOFORGE_MODRINTH_ID: " + modrinthId)
                        println("NEOFORGE_VERSION_TYPE: " + versionType)
                    }
                }
                """);

        String out = run(":fabric:printDsl", ":neoforge:printDsl").getOutput();

        // Fabric subproject sees every umbrella-declared value.
        assertTrue(out.contains("FABRIC_LIB_VERSION: 5.0.0"),
                "library.version inherits from umbrella: " + out);
        assertTrue(out.contains("FABRIC_PER_LOADER: true"),
                "library.perLoader inherits from umbrella: " + out);
        assertTrue(out.contains("FABRIC_MODRINTH_ID: umbrella-mod-slug"),
                "modrinth.projectId inherits from umbrella: " + out);
        assertTrue(out.contains("FABRIC_VERSION_TYPE: beta"),
                "release.versionType inherits from umbrella: " + out);
        assertTrue(out.contains("FABRIC_SOURCES_JAR: true"),
                "release.sourcesJar inherits from umbrella: " + out);

        // NeoForge sees the same inherited values — convention wiring isn't
        // single-shot, every subproject independently inherits.
        assertTrue(out.contains("NEOFORGE_LIB_VERSION: 5.0.0"),
                "library.version inherits on the second subproject too: " + out);
        assertTrue(out.contains("NEOFORGE_MODRINTH_ID: umbrella-mod-slug"),
                "modrinth.projectId inherits on the second subproject too: " + out);
        assertTrue(out.contains("NEOFORGE_VERSION_TYPE: beta"),
                "release.versionType inherits on the second subproject too: " + out);
    }

    @Test
    void subprojectOverridesUmbrellaValue() throws IOException {
        // Subproject's explicit .set(...) wins over the inherited convention —
        // matches Gradle's standard Property semantics. Pin the contract.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "umbrella-override"
                include(":fabric")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=umbrella-override
                mod_version=0.1.0
                minecraft_version=26.1
                """);
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    release {
                        versionType = "beta"
                    }
                }
                """);

        File fabric = new File(projectDir, "fabric");
        fabric.mkdirs();
        write(new File(fabric, "gradle.properties"), """
                loader=fabric
                loader_version=0.16.0
                """);
        write(new File(fabric, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    release {
                        // Local override of the umbrella's "beta".
                        versionType = "release"
                    }
                }

                tasks.register("printDsl") {
                    val ext = project.extensions.getByType(me.roundaround.allay.dsl.AllayExtension::class.java)
                    val versionType = ext.release.versionType.get()
                    doLast { println("FABRIC_VERSION_TYPE: " + versionType) }
                }
                """);

        String out = run(":fabric:printDsl").getOutput();
        assertTrue(out.contains("FABRIC_VERSION_TYPE: release"),
                "Local .set() beats the inherited convention: " + out);
    }

    @Test
    void umbrellaSkipsValidateRequiredButChildrenStillValidate() throws IOException {
        // Umbrella mode short-circuits past validateRequired() on the root —
        // a root project legitimately has no loader_version. But each child
        // subproject still runs its own validation; this test confirms the
        // umbrella's silent acceptance doesn't leak into the children.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "umbrella-validate"
                include(":fabric")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=umbrella-validate
                mod_version=0.1.0
                minecraft_version=26.1
                """);
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);

        File fabric = new File(projectDir, "fabric");
        fabric.mkdirs();
        // Fabric subproject: deliberately missing loader_version. Child
        // validation must fail.
        write(new File(fabric, "gradle.properties"), """
                loader=fabric
                """);
        write(new File(fabric, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);

        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(":fabric:help")
                .withProjectDir(projectDir)
                .buildAndFail();

        String out = result.getOutput();
        assertTrue(out.contains("loader_version"),
                "Fabric subproject still hits validateRequired even when umbrella skips it: " + out);
    }

    @Test
    void singleProjectWithEmptyPropertiesStillFailsValidation() throws IOException {
        // The umbrella check requires BOTH (no loader_version) AND (has
        // subprojects). A single-project consumer with no properties has
        // no subprojects, so it doesn't qualify as umbrella and must still
        // fail validation. (Regression guard for the original
        // AllayDisabledFunctionalTest.enabledSubprojectStillRequiresProperties
        // contract — the umbrella detection mustn't accidentally suppress
        // it.)
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"single-empty\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);

        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments("help")
                .withProjectDir(projectDir)
                .buildAndFail();

        String out = result.getOutput();
        assertTrue(out.contains("group_id"),
                "Single-project empty-properties consumer still validates: " + out);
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
