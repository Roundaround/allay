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
 * Verifies the {@code populateModResources} task is registered correctly
 * and respects library mode. The actual lang merge / mixin config gen /
 * manifest patching behavior is exhaustively unit-tested
 * ({@code LangFileMergerTest}, {@code MixinConfigGeneratorTest},
 * {@code FabricManifestPatcherTest}); end-to-end execution would require
 * Phase 5's network-dependent game artifacts to satisfy the
 * {@code processAnnotations → compileJava} chain, so it stays out of CI.
 */
class ResourcesConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    @Test
    void populateModResourcesRegisteredUnderAllayGroup() throws IOException {
        writeBuild("");
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("populateModResources"),
                "populateModResources task registered: " + out);
    }

    @Test
    void populateModResourcesEnabledByDefault() throws IOException {
        writeBuild("""
                tasks.register("printState") {
                    val pmr = tasks.named("populateModResources")
                    doLast { println("ENABLED: " + pmr.get().enabled) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: true"));
    }

    @Test
    void populateModResourcesDisabledInLibraryMode() throws IOException {
        writeBuild("""
                allay {
                    configureForLibrary()
                }
                tasks.register("printState") {
                    val pmr = tasks.named("populateModResources")
                    doLast { println("ENABLED: " + pmr.get().enabled) }
                }
                """);
        String out = run("printState").getOutput();
        assertTrue(out.contains("ENABLED: false"),
                "configureForLibrary() disables populateModResources per SPEC §4.5: " + out);
    }

    @Test
    void processResourcesDependsOnPopulateModResources() throws IOException {
        writeBuild("""
                tasks.register("printDeps") {
                    val pr = tasks.named("processResources")
                    doLast {
                        val deps = pr.get().taskDependencies.getDependencies(pr.get()).map { it.name }
                        println("DEPS: " + deps)
                    }
                }
                """);
        String out = run("printDeps").getOutput();
        assertTrue(out.contains("populateModResources"),
                "processResources depends on populateModResources: " + out);
    }

    @Test
    void libraryLangFilesMergeIntoConsumerLangOutput() throws IOException {
        // Build a fixture library JAR carrying assets/roundalib/lang/en_us.json.
        File libJar = new File(projectDir, "fixtures/roundalib-core-1.0.0+26.1.jar");
        libJar.getParentFile().mkdirs();
        try (var os = java.nio.file.Files.newOutputStream(libJar.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            jos.putNextEntry(new java.util.jar.JarEntry("assets/roundalib/lang/en_us.json"));
            jos.write("""
                    {"core.title": "From Library", "library.only": "Only In Library"}
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            jos.closeEntry();
        }

        // Project lang file under the consumer's own namespace, with one
        // collision and one project-only entry.
        File projectLangDir = new File(projectDir, "src/main/resources/assets/testmod/lang");
        projectLangDir.mkdirs();
        write(new File(projectLangDir, "en_us.json"),
                "{\"core.title\": \"From Consumer\", \"consumer.only\": \"Only In Consumer\"}");

        // Stub scan-result file the task will consume in lieu of processAnnotations'.
        // modAnnotations carries a single @Mod class matching mod_id="testmod"
        // so the TomlManifestPatcher's FML-side validator passes (only used
        // by the neoforge variant of this test, but harmless for the fabric one).
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{},"
                + "\"modAnnotations\":{\"com.example.testmod.TestMod\":\"testmod\"}}");

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-lib-lang-test\"\n");
        // Don't opt into the real library — that would force resolution of the
        // {libId}Bundle config against a Maven repo that doesn't have our fixture.
        // Instead, leave the consumer in non-bundling mode and manually populate
        // the task's libraryBundleJars + libraryAssetNamespace inputs with the
        // fixture JAR. This exercises the same code path PopulateModResourcesTask
        // would run in production.
        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                    libraryBundleJars.setFrom(files("fixtures/roundalib-core-1.0.0+26.1.jar"))
                    libraryAssetNamespace.set("roundalib")
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
        run("populateModResources");

        File mergedLang = new File(projectDir,
                "build/allay/resources/assets/testmod/lang/en_us.json");
        assertTrue(mergedLang.exists(),
                "Merged lang file written under the consumer namespace: " + mergedLang);

        String content = java.nio.file.Files.readString(mergedLang.toPath());
        // Project's value WINS on key collision (SPEC §5.4 step 4).
        assertTrue(content.contains("\"core.title\": \"From Consumer\""),
                "Project key WINS on collision with library: " + content);
        // Library-only entries flow through.
        assertTrue(content.contains("\"library.only\": \"Only In Library\""),
                "Library-only entries flow into merged output: " + content);
        // Consumer-only entries also flow through.
        assertTrue(content.contains("\"consumer.only\": \"Only In Consumer\""),
                "Project-only entries also present: " + content);

        // Staging dir must NOT remain in the final output (would ship in the JAR otherwise).
        File staging = new File(projectDir, "build/allay/resources/.library-lang-extract");
        assertFalse(staging.exists(),
                "Staging dir wiped after merge: " + staging);
    }

    @Test
    void libraryMixinConfigsAreExtractedRewrittenAndReferencedInPatchedManifest() throws IOException {
        // Build a fixture library JAR with a fabric.mod.json that references
        // one mixin config, plus the mixin config itself with a package field
        // pointing at the library's namespace.
        File libJar = new File(projectDir, "fixtures/roundalib-core-1.0.0+26.1.jar");
        libJar.getParentFile().mkdirs();
        try (var os = java.nio.file.Files.newOutputStream(libJar.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            jos.putNextEntry(new java.util.jar.JarEntry("fabric.mod.json"));
            jos.write("""
                    {
                      "schemaVersion": 1,
                      "id": "roundalib",
                      "mixins": ["roundalib.core.mixins.json"]
                    }
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            jos.closeEntry();
            jos.putNextEntry(new java.util.jar.JarEntry("roundalib.core.mixins.json"));
            jos.write("""
                    {
                      "required": true,
                      "minVersion": "0.8",
                      "package": "me.roundaround.roundalib.core.mixin",
                      "mixins": ["FooMixin"]
                    }
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            jos.closeEntry();
        }

        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{}}");

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-lib-mixin-test\"\n");
        // Same bypass pattern: skip the real bundle resolution so the test stays
        // hermetic. Manually populate all four library inputs on the task.
        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                    libraryBundleJars.setFrom(files("fixtures/roundalib-core-1.0.0+26.1.jar"))
                    libraryAssetNamespace.set("roundalib")
                    libraryPackagePrefix.set("me.roundaround.roundalib")
                    relocatedLibraryPackagePrefix.set("com.example.testmod.roundalib")
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        run("populateModResources");

        // The rewritten library mixin config landed in the populate output dir
        // with the consumer's modId prefix.
        File rewritten = new File(projectDir,
                "build/allay/resources/testmod.roundalib.core.mixins.json");
        assertTrue(rewritten.exists(),
                "Rewritten library mixin config emitted: " + rewritten);

        String configContent = java.nio.file.Files.readString(rewritten.toPath());
        assertTrue(configContent.contains("\"package\": \"com.example.testmod.roundalib.core.mixin\""),
                "Library mixin's package field rewritten to relocated namespace: " + configContent);
        assertTrue(configContent.contains("FooMixin"),
                "Library mixin class names preserved: " + configContent);

        // The consumer's fabric.mod.json now references the renamed library
        // mixin config in its mixins array.
        File patchedManifest = new File(projectDir, "build/allay/resources/fabric.mod.json");
        assertTrue(patchedManifest.exists(), "fabric.mod.json patched at expected path");
        String manifestContent = java.nio.file.Files.readString(patchedManifest.toPath());
        assertTrue(manifestContent.contains("testmod.roundalib.core.mixins.json"),
                "Library mixin config referenced in patched manifest's mixins array: " + manifestContent);
    }

    @Test
    void neoforgeLoaderResolvesToTomlPatcher() throws IOException {
        // Override populateModResources to skip its compileJava-tied dependencies
        // and feed it a stub scan result + a temporary resources directory so we
        // can run it directly without going through the network-dependent chain.
        writeNeoforgeBuild();
        run("populateModResources");

        // The TOML manifest should land at build/allay/resources/META-INF/neoforge.mods.toml.
        File manifest = new File(projectDir,
                "build/allay/resources/META-INF/neoforge.mods.toml");
        assertTrue(manifest.exists(), "NeoForge manifest produced at expected path");

        String content = java.nio.file.Files.readString(manifest.toPath());
        assertTrue(content.contains("modLoader = \"javafml\""),
                "Top-level modLoader filled: " + content);
        assertTrue(content.contains("[[mods]]"), "[[mods]] section present: " + content);
        assertTrue(content.contains("modId = \"testmod\""),
                "${modId} expanded to consumer's modId: " + content);
        assertTrue(content.contains("[[dependencies.testmod]]"),
                "[[dependencies.testmod]] table emitted: " + content);
        assertTrue(content.contains("modId = \"neoforge\""),
                "NeoForge dependency entry present: " + content);
        assertTrue(content.contains("modId = \"minecraft\""),
                "Minecraft dependency entry present: " + content);
    }

    @Test
    void fabricClassTweakerCopiedToOutputAtConsumerNamespacedPath() throws IOException {
        // SPEC §5.17: Fabric expects {modId}.classtweaker at the JAR root
        // (Class Tweakers are Fabric's v2 successor to access wideners;
        // the file extension changed from .accesswidener to .classtweaker).
        // The consumer authors this file at
        // src/main/resources/{modId}.classtweaker and populateModResources
        // copies it through to the output dir verbatim.
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{}}");

        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "testmod.classtweaker"), """
                classTweaker v1 official
                accessible class net/minecraft/client/gui/screens/Screen
                """);

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-ct-fabric-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        run("populateModResources");

        File copied = new File(projectDir,
                "build/allay/resources/testmod.classtweaker");
        assertTrue(copied.exists(),
                "Fabric class tweaker copied to output at {modId}.classtweaker: " + copied);

        String content = java.nio.file.Files.readString(copied.toPath());
        assertTrue(content.startsWith("classTweaker v1 official"),
                "Class Tweaker header preserved verbatim: " + content);
        assertTrue(content.contains("accessible class net/minecraft/client/gui/screens/Screen"),
                "Class Tweaker entries preserved verbatim: " + content);
    }

    @Test
    void neoforgeAccessTransformerCopiedToOutputAtMetaInfPath() throws IOException {
        // SPEC §5.17: NeoForge/Forge use a fixed META-INF/accesstransformer.cfg
        // path (not modId-prefixed). The consumer authors the file at
        // src/main/resources/META-INF/accesstransformer.cfg and the task
        // copies it through verbatim.
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{},"
                + "\"modAnnotations\":{\"com.example.testmod.TestMod\":\"testmod\"}}");

        File metaInfDir = new File(projectDir, "src/main/resources/META-INF");
        metaInfDir.mkdirs();
        write(new File(metaInfDir, "accesstransformer.cfg"), """
                public net.minecraft.client.gui.screens.Screen
                public-f net.minecraft.client.Minecraft field_71415_G
                """);

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-at-neoforge-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=21.0.0
                loader=neoforge
                """);

        run("populateModResources");

        File copied = new File(projectDir,
                "build/allay/resources/META-INF/accesstransformer.cfg");
        assertTrue(copied.exists(),
                "NeoForge AT copied to output at META-INF/accesstransformer.cfg: " + copied);

        String content = java.nio.file.Files.readString(copied.toPath());
        assertTrue(content.contains("public net.minecraft.client.gui.screens.Screen"),
                "AT entries preserved verbatim: " + content);
        assertTrue(content.contains("public-f net.minecraft.client.Minecraft field_71415_G"),
                "AT field entry preserved verbatim: " + content);
    }

    @Test
    void fabricClassTweakerManifestFieldPointsAtClassTweakerFile() throws IOException {
        // SPEC §5.17 step 3 (Fabric): when the consumer ships a
        // {modId}.classtweaker, populateModResources writes the file
        // through AND patches the fabric.mod.json's top-level
        // `accessWidener` field to point at it. The JSON field name
        // stays as `accessWidener` for backwards compatibility — Fabric
        // kept the field name after renaming the file format to "class
        // tweakers".
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{}}");

        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "testmod.classtweaker"), """
                classTweaker v1 official
                accessible class net/minecraft/client/gui/screens/Screen
                """);

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-ct-fabric-manifest-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        run("populateModResources");

        File manifest = new File(projectDir, "build/allay/resources/fabric.mod.json");
        assertTrue(manifest.exists(), "fabric.mod.json patched: " + manifest);
        String content = java.nio.file.Files.readString(manifest.toPath());
        assertTrue(content.contains("\"accessWidener\": \"testmod.classtweaker\""),
                "Fabric manifest's accessWidener field references the .classtweaker file: " + content);
    }

    @Test
    void neoforgeAccessTransformerEntryEmittedInPatchedManifest() throws IOException {
        // SPEC §5.17 step 3 (NeoForge/Forge): a root-level
        // [[accessTransformers]] file = "..." entry pointing at the
        // META-INF/accesstransformer.cfg the task copied through.
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{},"
                + "\"modAnnotations\":{\"com.example.testmod.TestMod\":\"testmod\"}}");

        File metaInfDir = new File(projectDir, "src/main/resources/META-INF");
        metaInfDir.mkdirs();
        write(new File(metaInfDir, "accesstransformer.cfg"),
                "public net.minecraft.client.gui.screens.Screen\n");

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-at-neoforge-manifest-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=21.0.0
                loader=neoforge
                """);

        run("populateModResources");

        File manifest = new File(projectDir,
                "build/allay/resources/META-INF/neoforge.mods.toml");
        assertTrue(manifest.exists());
        String content = java.nio.file.Files.readString(manifest.toPath());
        assertTrue(content.contains("[[accessTransformers]]"),
                "[[accessTransformers]] table emitted: " + content);
        assertTrue(content.contains("file = \"META-INF/accesstransformer.cfg\""),
                "AT entry points at the consumer-authored file: " + content);
    }

    @Test
    void manifestHookOmittedWhenConsumerDidNotAuthorAwFile() throws IOException {
        // When the consumer didn't ship an AW/AT, the manifest stays
        // free of the accessWidener field (Fabric) — the discovery and
        // patch steps no-op symmetrically.
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{}}");

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-aw-absent-manifest-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        run("populateModResources");

        File manifest = new File(projectDir, "build/allay/resources/fabric.mod.json");
        assertTrue(manifest.exists());
        String content = java.nio.file.Files.readString(manifest.toPath());
        assertFalse(content.contains("accessWidener"),
                "accessWidener field omitted when no consumer AW authored: " + content);
    }

    @Test
    void accessTransformsCopyStepSkippedWhenSourceFileAbsent() throws IOException {
        // When the consumer hasn't authored an AW/AT file, the copy step
        // silently no-ops. No output file appears at the conventional path.
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{}}");

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-aw-absent-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        run("populateModResources");

        File expectedPath = new File(projectDir,
                "build/allay/resources/testmod.classtweaker");
        assertFalse(expectedPath.exists(),
                "No class tweaker emitted when consumer didn't author one: " + expectedPath);
    }

    private void writeNeoforgeBuild() throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-resources-neoforge-test\"\n");
        // Stub scan-result file the task will consume in lieu of processAnnotations'.
        // modAnnotations carries a single @Mod class matching mod_id="testmod"
        // so the TomlManifestPatcher's FML-side validator passes (only used
        // by the neoforge variant of this test, but harmless for the fabric one).
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{},"
                + "\"modAnnotations\":{\"com.example.testmod.TestMod\":\"testmod\"}}");

        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                // Bypass the processAnnotations dep so we can run populateModResources
                // without triggering the compileJava → game-jar chain.
                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=21.0.0
                loader=neoforge
                """);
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
                "rootProject.name = \"allay-resources-test\"\n");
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
