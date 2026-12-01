package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@code gametestShadowJar} merges every {@code META-INF/services} file of the
 * same name — the harness library's own registrations plus the consumer's
 * gametest-source ones — and relocates both the file name and its entries into
 * the consumer's bundled-library namespace, so a {@code ServiceLoader} lookup
 * against the relocated interface still finds the consumer's tools.
 */
class GameTestShadowJarFunctionalTest {

    private static final String MC_VERSION = "26.1";

    @TempDir
    File projectDir;

    @Test
    void serviceFilesMergedAndRelocated() throws IOException {
        File repo = new File(projectDir, "fixture-repo");
        publishFixture(repo, "liba-core", List.of("com/example/liba/mcp/Tool"), null);
        publishFixture(repo, "liba-gametest", List.of("com/example/liba/gametest/BuiltinTool"),
                "com.example.liba.gametest.BuiltinTool\n");

        writeFile("settings.gradle.kts", "rootProject.name = \"gametest-shadow-test\"\n");
        writeFile("gradle.properties", """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=%s
                loader_version=0.16.0
                """.formatted(MC_VERSION));
        writeFile("build.gradle.kts", """
                plugins {
                    id("me.roundaround.allay")
                }

                repositories {
                    maven {
                        name = "fixture"
                        url = uri(file("fixture-repo"))
                    }
                }

                dependencies {
                    "libBundle"("com.example:liba-core:1.0")
                    "gametestImplementation"("com.example:liba-gametest:1.0")
                }

                listOf("compileJava", "compileApiJava", "processResources",
                       "processAnnotations", "populateModResources",
                       "generateConstants", "generateBundleInfo").forEach { name ->
                    tasks.findByName(name)?.enabled = false
                }
                val provisioningPrefixes = listOf(
                    "fetch", "merge", "extract", "resolveGameLibraries",
                    "genGameSources", "genPatchedGameSources", "linemapGameJar",
                    "linkGameSources", "patchGameJar", "applyLoaderPatches",
                    "applyNeoFormPatches", "installProductionLoader", "parseLaunchProfile",
                    "parseServerArgs")
                tasks.configureEach {
                    if (provisioningPrefixes.any { name.startsWith(it) }) {
                        enabled = false
                    }
                }
                """);
        writeFile("src/gametest/resources/META-INF/services/com.example.liba.mcp.Tool",
                "com.example.testmod.gametest.ConsumerTool\n");
        seedPatchedGameArtifact();

        run("gametestShadowJar");

        File[] jars = new File(projectDir, "build/libs").listFiles((d, n) -> n.endsWith("-gametest.jar"));
        assertNotNull(jars);
        assertEquals(1, jars.length, "one gametest jar built");
        try (JarFile jar = new JarFile(jars[0])) {
            assertNull(jar.getEntry("META-INF/services/com.example.liba.mcp.Tool"),
                    "the unrelocated service file is gone");
            JarEntry relocated = jar.getJarEntry("META-INF/services/com.example.testmod.liba.mcp.Tool");
            assertNotNull(relocated, "the service file is renamed to the relocated interface");
            String content = new String(jar.getInputStream(relocated).readAllBytes(), StandardCharsets.UTF_8);
            Set<String> entries = content.lines().map(String::trim).filter(l -> !l.isEmpty())
                    .collect(Collectors.toSet());
            assertEquals(Set.of(
                            "com.example.testmod.liba.gametest.BuiltinTool",
                            "com.example.testmod.gametest.ConsumerTool"),
                    entries,
                    "both registrations survive, the library's relocated: " + content);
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

    private void publishFixture(File repo, String artifactId, List<String> classes, String toolService)
            throws IOException {
        File dir = new File(repo, "com/example/" + artifactId + "/1.0");
        Files.createDirectories(dir.toPath());
        try (OutputStream os = Files.newOutputStream(new File(dir, artifactId + "-1.0.jar").toPath());
             JarOutputStream jos = new JarOutputStream(os)) {
            for (String internalName : classes) {
                jos.putNextEntry(new JarEntry(internalName + ".class"));
                jos.write(synthesizeEmptyClass(internalName));
                jos.closeEntry();
            }
            if (toolService != null) {
                jos.putNextEntry(new JarEntry("META-INF/services/com.example.liba.mcp.Tool"));
                jos.write(toolService.getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
        }
        Files.writeString(new File(dir, artifactId + "-1.0.pom").toPath(), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>%s</artifactId>
                    <version>1.0</version>
                    <packaging>jar</packaging>
                </project>
                """.formatted(artifactId));
    }

    private static byte[] synthesizeEmptyClass(String internalName) {
        org.objectweb.asm.ClassWriter cw =
                new org.objectweb.asm.ClassWriter(org.objectweb.asm.ClassWriter.COMPUTE_MAXS);
        cw.visit(org.objectweb.asm.Opcodes.V17,
                org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_FINAL,
                internalName, null, "java/lang/Object", null);
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** See {@code ConfigurationCacheRegressionFunctionalTest#seedPatchedGameArtifact}. */
    private void seedPatchedGameArtifact() throws IOException {
        File artifactDir = new File(projectDir,
                ".gradle/allay/game/repo/allay/minecraft/patched-client-fabric/" + MC_VERSION);
        Files.createDirectories(artifactDir.toPath());
        try (OutputStream out = Files.newOutputStream(
                new File(artifactDir, "patched-client-fabric-" + MC_VERSION + ".jar").toPath());
             JarOutputStream jarOut = new JarOutputStream(out)) {
            jarOut.setComment("allay stub patched-client");
        }
        Files.writeString(new File(artifactDir, "patched-client-fabric-" + MC_VERSION + ".pom").toPath(), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>allay.minecraft</groupId>
                  <artifactId>patched-client-fabric</artifactId>
                  <version>%s</version>
                </project>
                """.formatted(MC_VERSION));
    }

    private void writeFile(String path, String content) throws IOException {
        File file = new File(projectDir, path);
        Files.createDirectories(file.getParentFile().toPath());
        Files.writeString(file.toPath(), content);
    }
}
