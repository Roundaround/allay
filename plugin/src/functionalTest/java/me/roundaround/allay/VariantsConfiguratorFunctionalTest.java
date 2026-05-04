package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the variantJars task registers when variants are declared,
 * stays absent when they aren't, and produces the expected per-variant
 * binary + sources JARs with the Allay-Variant manifest attribute and
 * the patched mod manifest. Bypasses the standard jar/sourcesJar
 * dependency chain by feeding pre-built fixture JARs into the task's
 * inputs so the test stays hermetic (real jar production needs the
 * full processResources → populateModResources → processAnnotations →
 * compileJava → game-jar chain).
 */
class VariantsConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void variantJarsRegisteredButDisabledWhenNoUserVariants() throws IOException {
        writeBuild("""
                tasks.register("printState") {
                    val vj = tasks.named("variantJars")
                    doLast { println("ENABLED: " + vj.get().enabled) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: false"),
                "BASE-only project disables variantJars: " + out);
    }

    @Test
    void variantJarsEnabledWhenVariantsDeclared() throws IOException {
        writeBuild("""
                allay {
                    variants {
                        create("ALPHA", "BETA")
                    }
                }
                tasks.register("printState") {
                    val vj = tasks.named("variantJars")
                    doLast { println("ENABLED: " + vj.get().enabled) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: true"),
                "Declaring variants enables variantJars: " + out);
    }

    @Test
    void variantJarsDisabledInLibraryMode() throws IOException {
        writeBuild("""
                allay {
                    configureForLibrary()
                    variants {
                        create("ALPHA")
                    }
                }
                tasks.register("printState") {
                    val vj = tasks.named("variantJars")
                    doLast { println("ENABLED: " + vj.get().enabled) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: false"),
                "library mode disables variantJars even when variants declared: " + out);
    }

    @Test
    void runningProducesPerVariantBinaryAndSourcesJars() throws IOException {
        // Build minimal fixture JARs that the task can patch.
        File baseJar = new File(projectDir, "base/testmod-0.1.0+26.1.jar");
        baseJar.getParentFile().mkdirs();
        writeFixtureBinaryJar(baseJar);

        File baseSourcesJar = new File(projectDir, "base/testmod-0.1.0+26.1-sources.jar");
        writeFixtureSourcesJar(baseSourcesJar);

        writeBuild("""
                import me.roundaround.allay.variants.VariantJarsTask

                allay {
                    variants {
                        create("ALPHA", "BETA")
                    }
                }

                tasks.named<VariantJarsTask>("variantJars") {
                    setDependsOn(emptySet<Any>())
                    inputJar.set(file("base/testmod-0.1.0+26.1.jar"))
                    inputSourcesJar.set(file("base/testmod-0.1.0+26.1-sources.jar"))
                }
                """);

        run("variantJars");

        File outDir = new File(projectDir, "build/variants");
        assertTrue(new File(outDir, "testmod-0.1.0+26.1-ALPHA.jar").exists(),
                "ALPHA binary JAR produced");
        assertTrue(new File(outDir, "testmod-0.1.0+26.1-BETA.jar").exists(),
                "BETA binary JAR produced");
        assertTrue(new File(outDir, "testmod-0.1.0+26.1-ALPHA-sources.jar").exists(),
                "ALPHA sources JAR produced");
        assertTrue(new File(outDir, "testmod-0.1.0+26.1-BETA-sources.jar").exists(),
                "BETA sources JAR produced");
    }

    @Test
    void variantBinaryJarHasAllayVariantInManifestAndPatchedModJson() throws IOException {
        File baseJar = new File(projectDir, "base/testmod-0.1.0+26.1.jar");
        baseJar.getParentFile().mkdirs();
        writeFixtureBinaryJar(baseJar);

        File baseSourcesJar = new File(projectDir, "base/testmod-0.1.0+26.1-sources.jar");
        writeFixtureSourcesJar(baseSourcesJar);

        writeBuild("""
                import me.roundaround.allay.variants.VariantJarsTask

                allay {
                    variants {
                        create("ALPHA")
                    }
                }

                tasks.named<VariantJarsTask>("variantJars") {
                    setDependsOn(emptySet<Any>())
                    inputJar.set(file("base/testmod-0.1.0+26.1.jar"))
                    inputSourcesJar.set(file("base/testmod-0.1.0+26.1-sources.jar"))
                }
                """);
        run("variantJars");

        File alphaJar = new File(projectDir, "build/variants/testmod-0.1.0+26.1-ALPHA.jar");
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(alphaJar)) {
            // Allay-Variant manifest attribute upserted.
            String mfContent = new String(jar.getInputStream(jar.getEntry("META-INF/MANIFEST.MF"))
                    .readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(mfContent.contains("Allay-Variant: ALPHA"),
                    "MANIFEST.MF includes Allay-Variant attribute: " + mfContent);

            // fabric.mod.json patched: name has " (ALPHA)" suffix, description has variant line.
            String modJsonContent = new String(jar.getInputStream(jar.getEntry("fabric.mod.json"))
                    .readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(modJsonContent.contains("Test Mod (ALPHA)"),
                    "fabric.mod.json name suffixed with variant: " + modJsonContent);
            assertTrue(modJsonContent.contains("Mod variant: ALPHA."),
                    "fabric.mod.json description has variant line: " + modJsonContent);
        }
    }

    private void writeFixtureBinaryJar(File target) throws IOException {
        try (OutputStream os = Files.newOutputStream(target.toPath());
             JarOutputStream jos = new JarOutputStream(os)) {
            putEntry(jos, "META-INF/MANIFEST.MF",
                    "Manifest-Version: 1.0\nAllay-Plugin-Version: 0.1.0-SNAPSHOT\n\n");
            putEntry(jos, "fabric.mod.json", """
                    {
                      "schemaVersion": 1,
                      "id": "testmod",
                      "name": "Test Mod",
                      "version": "0.1.0+26.1",
                      "description": "Original description. Built with Allay v0.1.0-SNAPSHOT."
                    }
                    """);
        }
    }

    private void writeFixtureSourcesJar(File target) throws IOException {
        try (OutputStream os = Files.newOutputStream(target.toPath());
             JarOutputStream jos = new JarOutputStream(os)) {
            putEntry(jos, "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n\n");
            // No Constants.java here — keeps the test focused on the binary JAR's
            // manifest + Allay-Variant assertions; the sources rewriter is unit-tested.
        }
    }

    private static void putEntry(JarOutputStream jos, String name, String content) throws IOException {
        jos.putNextEntry(new JarEntry(name));
        jos.write(content.getBytes(StandardCharsets.UTF_8));
        jos.closeEntry();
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
                "rootProject.name = \"allay-variants-test\"\n");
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
