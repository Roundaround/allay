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
 * Verifies the {@code libBundle} configuration's contract — phase 2 of
 * AL-002: no DSL block, no project properties, no perLoader substitution
 * rule. Bundling activation is "any dep declared on libBundle"; per-library
 * identity (which drives Shadow relocation, asset namespace rewriting,
 * mixin extraction, etc.) is derived from each resolved artifact's
 * {@code ModuleVersionIdentifier} at task execution time.
 */
class LibraryBundleConfiguratorFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void libBundleAlwaysCreatedRegardlessOfDeps() throws IOException {
        // libBundle is registered at plugin-apply time — no gating on
        // properties or DSL state. An empty configuration just resolves
        // to an empty file list at JAR time and the Shadow task degrades
        // to a plain copy.
        writeBuild("""
                tasks.register("printBundle") {
                    val bundle = configurations.findByName("libBundle")
                    val sources = configurations.findByName("libBundleSources")
                    doLast {
                        println("BUNDLE: " + (bundle?.name ?: "<missing>"))
                        println("SOURCES: " + (sources?.name ?: "<missing>"))
                        println("BUNDLE_DEPS: " + (bundle?.dependencies?.size ?: -1))
                    }
                }
                """);
        writeGradleProperties("");

        String out = run("printBundle").getOutput();
        assertTrue(out.contains("BUNDLE: libBundle"),
                "libBundle created at plugin-apply: " + out);
        assertTrue(out.contains("SOURCES: libBundleSources"),
                "Sources sibling created at plugin-apply: " + out);
        assertTrue(out.contains("BUNDLE_DEPS: 0"),
                "No deps until consumer adds them: " + out);
    }

    @Test
    void consumerDeclaredLibBundleDepsLandOnTheConfiguration() throws IOException {
        writeBuild("""
                dependencies {
                    "libBundle"("me.roundaround:samplelib:1.0.0")
                    "libBundle"("me.roundaround:trove-fabric-core:5.0.0+26.1")
                }
                tasks.register("printDeps") {
                    val bundle = configurations.named("libBundle").get()
                    val deps = bundle.dependencies.map { "${it.group}:${it.name}:${it.version}" }
                    doLast {
                        println("BUNDLE_DEP_COUNT: " + deps.size)
                        deps.forEach { println("BUNDLE_DEP: " + it) }
                    }
                }
                """);
        writeGradleProperties("");

        String out = run("printDeps").getOutput();
        assertTrue(out.contains("BUNDLE_DEP_COUNT: 2"),
                "Both declared deps land on libBundle: " + out);
        assertTrue(out.contains("BUNDLE_DEP: me.roundaround:samplelib:1.0.0"),
                "First dep: " + out);
        assertTrue(out.contains("BUNDLE_DEP: me.roundaround:trove-fabric-core:5.0.0+26.1"),
                "Second dep: " + out);
    }

    @Test
    void bundleExtendsCompileAndRuntimeAndTestClasspaths() throws IOException {
        // libBundle must feed compileClasspath + runtimeClasspath + their
        // test siblings so consumer source that references library types
        // compiles.
        writeBuild("""
                tasks.register("printExtensions") {
                    val bundle = configurations.named("libBundle").get()
                    val cc = configurations.named("compileClasspath").get()
                    val rc = configurations.named("runtimeClasspath").get()
                    val tcc = configurations.named("testCompileClasspath").get()
                    val trc = configurations.named("testRuntimeClasspath").get()
                    doLast {
                        println("CC_EXTENDS_BUNDLE: " + cc.extendsFrom.contains(bundle))
                        println("RC_EXTENDS_BUNDLE: " + rc.extendsFrom.contains(bundle))
                        println("TCC_EXTENDS_BUNDLE: " + tcc.extendsFrom.contains(bundle))
                        println("TRC_EXTENDS_BUNDLE: " + trc.extendsFrom.contains(bundle))
                    }
                }
                """);
        writeGradleProperties("");

        String out = run("printExtensions").getOutput();
        assertTrue(out.contains("CC_EXTENDS_BUNDLE: true"));
        assertTrue(out.contains("RC_EXTENDS_BUNDLE: true"));
        assertTrue(out.contains("TCC_EXTENDS_BUNDLE: true"));
        assertTrue(out.contains("TRC_EXTENDS_BUNDLE: true"));
    }

    @Test
    void generateBundleInfoTaskAlwaysRegisteredButDisabledInLibraryMode() throws IOException {
        writeBuild("""
                allay {
                    configureForLibrary()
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
    void shadowJarRegisteredButDisabledWhenNoLibBundleDeps() throws IOException {
        // shadowJar is registered at plugin-apply (so build scripts can
        // configure it via tasks.named). With no libBundle deps it's
        // disabled — no point shading an empty bundle.
        writeBuild("""
                tasks.register("printState") {
                    val shadow = tasks.named("shadowJar")
                    doLast {
                        println("SHADOW_PRESENT: " + (shadow.get() != null))
                        println("SHADOW_ENABLED: " + shadow.get().enabled)
                    }
                }
                """);
        writeGradleProperties("");

        String out = run("printState").getOutput();
        assertTrue(out.contains("SHADOW_PRESENT: true"));
        assertTrue(out.contains("SHADOW_ENABLED: false"),
                "shadowJar disabled when libBundle is empty: " + out);
    }

    @Test
    void libraryModeKeepsStandardJarEnabledAndDisablesEverythingBundlingSpecific() throws IOException {
        writeBuild("""
                allay {
                    configureForLibrary()
                }
                tasks.register("printAllStates") {
                    val jar = tasks.named("jar")
                    val shadow = tasks.named("shadowJar")
                    val bi = tasks.named("generateBundleInfo")
                    val pmr = tasks.named("populateModResources")
                    val gc = tasks.named("generateConstants")
                    doLast {
                        println("JAR: " + jar.get().enabled)
                        println("SHADOW: " + shadow.get().enabled)
                        println("GEN_BUNDLE_INFO: " + bi.get().enabled)
                        println("POPULATE: " + pmr.get().enabled)
                        println("GEN_CONSTANTS: " + gc.get().enabled)
                    }
                }
                """);
        writeGradleProperties("");

        String out = run("printAllStates").getOutput();
        assertTrue(out.contains("JAR: true"));
        assertTrue(out.contains("SHADOW: false"));
        assertTrue(out.contains("GEN_BUNDLE_INFO: false"));
        assertTrue(out.contains("POPULATE: false"));
        assertTrue(out.contains("GEN_CONSTANTS: false"));
    }

    @Test
    void shadowJarEnabledAndStandardJarDisabledWhenLibBundleHasDeps() throws IOException {
        writeBuild("""
                dependencies {
                    "libBundle"("me.roundaround:samplelib:1.0.0")
                }
                tasks.register("printState") {
                    val shadow = tasks.named("shadowJar")
                    val jar = tasks.named("jar")
                    val assemble = tasks.named("assemble")
                    val assembleDeps = assemble.get().taskDependencies.getDependencies(assemble.get()).map { it.name }
                    doLast {
                        println("SHADOW_ENABLED: " + shadow.get().enabled)
                        println("SHADOW_CLASSIFIER: " + (shadow.get() as org.gradle.jvm.tasks.Jar).archiveClassifier.get())
                        println("JAR_ENABLED: " + jar.get().enabled)
                        println("ASSEMBLE_DEPS: " + assembleDeps)
                    }
                }
                """);
        writeGradleProperties("");

        String out = run("printState").getOutput();
        assertTrue(out.contains("SHADOW_ENABLED: true"),
                "shadowJar enabled when libBundle has any dep: " + out);
        assertTrue(out.contains("SHADOW_CLASSIFIER: \n") || out.contains("SHADOW_CLASSIFIER: "),
                "shadowJar's archive classifier is empty (it IS the canonical artifact): " + out);
        assertFalse(out.contains("SHADOW_CLASSIFIER: shadow"));
        assertFalse(out.contains("SHADOW_CLASSIFIER: all"));
        assertTrue(out.contains("JAR_ENABLED: false"),
                "Standard jar disabled when shadowJar takes over: " + out);
        assertTrue(out.contains("ASSEMBLE_DEPS: ") && out.contains("shadowJar"),
                "assemble depends on shadowJar: " + out);
    }

    @Test
    void shadowJarConfigurationsClearedWhenDisabled() throws IOException {
        // AL-049 regression guard. Shadow's default `configurations` list is
        // `runtimeClasspath`, which transitively pulls in
        // GameArtifactConfigurator's `p.files(launchClasspath)` — a
        // FileCollection whose Provider reads parseLaunchProfile's output
        // manifest at resolution time. When `publishToMavenLocal` triggers
        // task-graph construction in library mode, Gradle walks shadowJar's
        // inputs and tries to resolve runtimeClasspath, which fails with
        // "Querying the mapped value of … before task 'parseLaunchProfile'
        // has completed". The fix in registerShadowJarConfigurationAction
        // clears shadowJar's configurations list whenever the task is going
        // to be disabled, so the launch-profile-reading FileCollection
        // doesn't get walked.
        writeBuild("""
                allay {
                    configureForLibrary()
                }
                tasks.register("printShadowConfigs") {
                    val shadow = tasks.named("shadowJar",
                        com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar::class.java)
                    doLast {
                        val configs = shadow.get().configurations.get()
                        println("SHADOW_CONFIGS_SIZE: " + configs.size)
                    }
                }
                """);
        writeGradleProperties("");

        String out = run("printShadowConfigs").getOutput();
        assertTrue(out.contains("SHADOW_CONFIGS_SIZE: 0"),
                "library mode clears shadowJar's configurations so runtimeClasspath isn't walked: " + out);
    }

    @Test
    void shadowJarConfigurationsClearedWhenNoLibBundleDeps() throws IOException {
        // Sibling to shadowJarConfigurationsClearedWhenDisabled — same AL-049
        // fix applies on the "no libBundle deps declared" branch (also
        // disables shadowJar). This is the common case for consumer mods
        // that pull a libBundle dep conditionally; without deps they hit
        // the same task-graph-construction path as library mode.
        writeBuild("""
                tasks.register("printShadowConfigs") {
                    val shadow = tasks.named("shadowJar",
                        com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar::class.java)
                    doLast {
                        val configs = shadow.get().configurations.get()
                        println("SHADOW_CONFIGS_SIZE: " + configs.size)
                    }
                }
                """);
        writeGradleProperties("");

        String out = run("printShadowConfigs").getOutput();
        assertTrue(out.contains("SHADOW_CONFIGS_SIZE: 0"),
                "no-libBundle-deps clears shadowJar's configurations too: " + out);
    }

    @Test
    void multiLibraryBundleFromMultipleGroupsResolvesPerLibraryIdentities() throws IOException {
        // Stand up a fixture maven repo with two unrelated tiny JARs from
        // different groups, both on libBundle. The shadowJar's doFirst
        // walks resolved artifacts and registers one Shadow relocation
        // per library identity — the test just verifies both JARs land
        // in the resolved file list (full end-to-end shading is the
        // examplemod/trove-bundle-test path).
        File libA = new File(projectDir, "fixture-repo/com/example/liba/1.0/liba-1.0.jar");
        libA.getParentFile().mkdirs();
        try (var os = java.nio.file.Files.newOutputStream(libA.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            jos.putNextEntry(new java.util.jar.JarEntry("com/example/liba/Marker.class"));
            jos.write(synthesizeEmptyClass("com/example/liba/Marker"));
            jos.closeEntry();
        }
        write(new File(libA.getParentFile(), "liba-1.0.pom"), stubPom("com.example", "liba", "1.0"));

        File libB = new File(projectDir, "fixture-repo/org/sample/libb/2.0/libb-2.0.jar");
        libB.getParentFile().mkdirs();
        try (var os = java.nio.file.Files.newOutputStream(libB.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            jos.putNextEntry(new java.util.jar.JarEntry("org/sample/libb/Marker.class"));
            jos.write(synthesizeEmptyClass("org/sample/libb/Marker"));
            jos.closeEntry();
        }
        write(new File(libB.getParentFile(), "libb-2.0.pom"), stubPom("org.sample", "libb", "2.0"));

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-multi-library-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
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
                    "libBundle"("com.example:liba:1.0")
                    "libBundle"("org.sample:libb:2.0")
                }

                tasks.register("printResolvedFiles") {
                    val files = configurations.named("libBundle").get().files
                    doLast {
                        files.forEach { println("RESOLVED: " + it.name) }
                    }
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        String out = run("printResolvedFiles").getOutput();
        assertTrue(out.contains("RESOLVED: liba-1.0.jar"),
                "First library resolved: " + out);
        assertTrue(out.contains("RESOLVED: libb-2.0.jar"),
                "Second library resolved: " + out);
    }

    private static String stubPom(String group, String artifactId, String version) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>%s</groupId>
                    <artifactId>%s</artifactId>
                    <version>%s</version>
                    <packaging>jar</packaging>
                </project>
                """.formatted(group, artifactId, version);
    }

    private static byte[] synthesizeEmptyClass(String internalName) {
        org.objectweb.asm.ClassWriter cw =
                new org.objectweb.asm.ClassWriter(org.objectweb.asm.ClassWriter.COMPUTE_MAXS);
        cw.visit(org.objectweb.asm.Opcodes.V17,
                org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_FINAL,
                internalName,
                null,
                "java/lang/Object",
                null);
        cw.visitEnd();
        return cw.toByteArray();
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
