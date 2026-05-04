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
 * Verifies SPEC §5.4 step 1 — library bundle resolution.
 *
 * <p>The {@code {libId}Bundle} configuration must be created when the
 * consumer opts into a library, populated with the per-module artifact
 * coordinates, non-transitive (so the library's own deps don't leak onto
 * the consumer's runtime), and accompanied by a {@code Sources} sibling
 * for IDE attach. None of these should appear when the library isn't
 * opted in OR when the project itself IS the library.
 *
 * <p>These tests use a tiny inline {@code printBundleConfig} task that
 * pulls names + dep counts off the {@link org.gradle.api.artifacts.Configuration}
 * objects directly — the standard {@code dependencies} task only shows
 * configurations on the public surface, and bundle configs are
 * intentionally non-visible.
 */
class LibraryBundleConfiguratorFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void noBundleConfigWhenLibraryNotOptedIn() throws IOException {
        writeBuild("""
                tasks.register("printBundle") {
                    val byName = configurations.findByName("roundalibBundle")
                    doLast { println("BUNDLE: " + (byName?.name ?: "<missing>")) }
                }
                """);
        writeGradleProperties("");

        String out = run("printBundle").getOutput();
        assertTrue(out.contains("BUNDLE: <missing>"),
                "No bundle config created when consumer did not opt into a library: " + out);
    }

    @Test
    void noBundleConfigInLibraryMode() throws IOException {
        writeBuild("""
                allay {
                    configureForLibrary()
                    library {
                        version.set("1.0.0")
                        modules.set(setOf("core", "gui"))
                    }
                }
                tasks.register("printBundle") {
                    val byName = configurations.findByName("roundalibBundle")
                    doLast { println("BUNDLE: " + (byName?.name ?: "<missing>")) }
                }
                """);
        writeGradleProperties("");

        String out = run("printBundle").getOutput();
        assertTrue(out.contains("BUNDLE: <missing>"),
                "library-mode projects don't bundle themselves — no bundle config: " + out);
    }

    @Test
    void bundleConfigCreatedWithPerModuleDependencies() throws IOException {
        writeBuild("""
                allay {
                    library {
                        version.set("1.0.0")
                        modules.set(setOf("core", "gui"))
                    }
                }
                tasks.register("printBundle") {
                    val bundle = configurations.findByName("roundalibBundle")!!
                    val sources = configurations.findByName("roundalibBundleSources")!!
                    val bundleDeps = bundle.dependencies.map { "${it.group}:${it.name}:${it.version}" }
                    val srcDeps = sources.dependencies.map { "${it.group}:${it.name}:${it.version}" }
                    val transitive = bundle.isTransitive
                    val canBeConsumed = bundle.isCanBeConsumed
                    val canBeResolved = bundle.isCanBeResolved
                    doLast {
                        bundleDeps.forEach { println("BUNDLE_DEP: " + it) }
                        srcDeps.forEach { println("SOURCES_DEP: " + it) }
                        println("TRANSITIVE: " + transitive)
                        println("CAN_BE_CONSUMED: " + canBeConsumed)
                        println("CAN_BE_RESOLVED: " + canBeResolved)
                    }
                }
                """);
        writeGradleProperties("");

        String out = run("printBundle").getOutput();
        // Coordinate format: {libGroup}:{libId}-{module}:{version}+{minecraftVersion}
        assertTrue(out.contains("BUNDLE_DEP: me.roundaround:roundalib-core:1.0.0+26.1"),
                "core module wired with version+mc-version suffix: " + out);
        assertTrue(out.contains("BUNDLE_DEP: me.roundaround:roundalib-gui:1.0.0+26.1"),
                "gui module wired: " + out);
        assertTrue(out.contains("SOURCES_DEP: me.roundaround:roundalib-core:1.0.0+26.1"),
                "Sources sibling has the same modules: " + out);
        assertTrue(out.contains("TRANSITIVE: false"),
                "Bundle config is non-transitive (library deps owned by consumer's normal config): " + out);
        assertTrue(out.contains("CAN_BE_CONSUMED: false"),
                "Bundle config is not consumable (internal plumbing, not a publication target): " + out);
        assertTrue(out.contains("CAN_BE_RESOLVED: true"),
                "Bundle config is resolvable so the Shadow JAR can read files off it: " + out);
    }

    @Test
    void perLoaderFlagInsertsLoaderSegmentInArtifactIds() throws IOException {
        writeBuild("""
                allay {
                    library {
                        coordinates.set("me.roundaround:trove")
                        version.set("0.2.0")
                        perLoader.set(true)
                        modules.set(setOf("core"))
                    }
                }
                tasks.register("printBundle") {
                    val deps = configurations.findByName("troveBundle")!!.dependencies
                            .map { "${it.group}:${it.name}:${it.version}" }
                    doLast { deps.forEach { println("BUNDLE_DEP: " + it) } }
                }
                """);
        writeGradleProperties("");

        String out = run("printBundle").getOutput();
        // perLoader=true + loader=fabric (default) → trove-fabric-core
        assertTrue(out.contains("BUNDLE_DEP: me.roundaround:trove-fabric-core:0.2.0+26.1"),
                "perLoader inserts loader segment between libId and module: " + out);
        assertFalse(out.contains("BUNDLE_DEP: me.roundaround:trove-core:"),
                "Non-perLoader form must NOT appear when perLoader=true: " + out);
    }

    @Test
    void generateBundleInfoTaskAlwaysRegisteredButDisabledWhenLibraryInactive() throws IOException {
        writeBuild("""
                tasks.register("printState") {
                    val task = tasks.named("generateBundleInfo")
                    doLast { println("ENABLED: " + task.get().enabled) }
                }
                """);
        writeGradleProperties("");

        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: false"),
                "generateBundleInfo registered but disabled when library not opted in: " + out);
    }

    @Test
    void generateBundleInfoTaskDisabledInLibraryMode() throws IOException {
        writeBuild("""
                allay {
                    configureForLibrary()
                    library {
                        version.set("1.0.0")
                        modules.set(setOf("core"))
                    }
                }
                tasks.register("printState") {
                    val task = tasks.named("generateBundleInfo")
                    doLast { println("ENABLED: " + task.get().enabled) }
                }
                """);
        writeGradleProperties("");

        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: false"),
                "library-mode projects don't generate BundleInfo for themselves: " + out);
    }

    @Test
    void generateBundleInfoEmitsClassUnderLibraryNamespace() throws IOException {
        writeBuild("""
                allay {
                    library {
                        version.set("1.0.0")
                        modules.set(setOf("core"))
                    }
                }
                """);
        writeGradleProperties("");

        run("generateBundleInfo");

        File generated = new File(projectDir,
                "build/generated/sources/java/bundle-info/me/roundaround/roundalib/gen/BundleInfo.java");
        assertTrue(generated.exists(),
                "BundleInfo.java written under the LIBRARY namespace, not the consumer's. "
                        + "Path = " + generated);

        String content = java.nio.file.Files.readString(generated.toPath());
        assertTrue(content.contains("package me.roundaround.roundalib.gen;"),
                "package matches library namespace: " + content);
        assertTrue(content.contains("MOD_ID = \"testmod\""),
                "consumer's mod_id injected into the library namespace: " + content);
        assertTrue(content.contains("FULL_VERSION = \"0.1.0+26.1\""),
                "FULL_VERSION uses {modVersion}+{minecraftVersion} layout: " + content);
    }

    @Test
    void generateBundleInfoHonorsAlternativeLibraryCoordinates() throws IOException {
        writeBuild("""
                allay {
                    library {
                        coordinates.set("me.roundaround:trove")
                        version.set("0.2.0")
                        modules.set(setOf("core"))
                    }
                }
                """);
        writeGradleProperties("");

        run("generateBundleInfo");

        File generated = new File(projectDir,
                "build/generated/sources/java/bundle-info/me/roundaround/trove/gen/BundleInfo.java");
        assertTrue(generated.exists(),
                "Trove namespace honored: " + generated);
    }

    @Test
    void moduleDependencyExpansionIncludesTransitiveModules() throws IOException {
        writeBuild("""
                allay {
                    library {
                        version.set("1.0.0")
                        modules.set(setOf("gui"))
                        moduleDependencies.set(mapOf(
                            "gui" to setOf("core")
                        ))
                    }
                }
                tasks.register("printBundle") {
                    val deps = configurations.findByName("roundalibBundle")!!.dependencies
                            .map { it.name }
                    doLast { deps.forEach { println("BUNDLE_DEP_NAME: " + it) } }
                }
                """);
        writeGradleProperties("");

        String out = run("printBundle").getOutput();
        assertTrue(out.contains("BUNDLE_DEP_NAME: roundalib-gui"),
                "Requested module 'gui' present: " + out);
        assertTrue(out.contains("BUNDLE_DEP_NAME: roundalib-core"),
                "Transitive 'core' (declared as gui's dep) auto-included: " + out);
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private void writeBuild(String extraBlock) throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-library-bundle-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                """ + extraBlock);
    }

    private void writeGradleProperties(String extraProps) throws IOException {
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """ + extraProps);
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
