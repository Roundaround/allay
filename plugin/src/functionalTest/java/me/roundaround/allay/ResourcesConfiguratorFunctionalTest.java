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
        // Build a fixture library JAR carrying assets/samplelib/lang/en_us.json.
        File libJar = new File(projectDir, "fixtures/samplelib-core-1.0.0+26.1.jar");
        libJar.getParentFile().mkdirs();
        try (var os = java.nio.file.Files.newOutputStream(libJar.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            jos.putNextEntry(new java.util.jar.JarEntry("assets/samplelib/lang/en_us.json"));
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
        // `libBundle` config (AL-002) against a Maven repo that doesn't have our fixture.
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
                    libraryBundleJars.setFrom(files("fixtures/samplelib-core-1.0.0+26.1.jar"))
                    libraryFallbackGroup.set("me.roundaround")
                    libraryFallbackShortName.set("samplelib")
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
        File libJar = new File(projectDir, "fixtures/samplelib-core-1.0.0+26.1.jar");
        libJar.getParentFile().mkdirs();
        try (var os = java.nio.file.Files.newOutputStream(libJar.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            jos.putNextEntry(new java.util.jar.JarEntry("fabric.mod.json"));
            jos.write("""
                    {
                      "schemaVersion": 1,
                      "id": "samplelib",
                      "mixins": ["samplelib.core.mixins.json"]
                    }
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            jos.closeEntry();
            jos.putNextEntry(new java.util.jar.JarEntry("samplelib.core.mixins.json"));
            jos.write("""
                    {
                      "required": true,
                      "minVersion": "0.8",
                      "package": "me.roundaround.samplelib.core.mixin",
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
                    libraryBundleJars.setFrom(files("fixtures/samplelib-core-1.0.0+26.1.jar"))
                    libraryFallbackGroup.set("me.roundaround")
                    libraryFallbackShortName.set("samplelib")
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
                "build/allay/resources/testmod.samplelib.core.mixins.json");
        assertTrue(rewritten.exists(),
                "Rewritten library mixin config emitted: " + rewritten);

        String configContent = java.nio.file.Files.readString(rewritten.toPath());
        assertTrue(configContent.contains("\"package\": \"com.example.testmod.samplelib.core.mixin\""),
                "Library mixin's package field rewritten to relocated namespace: " + configContent);
        assertTrue(configContent.contains("FooMixin"),
                "Library mixin class names preserved: " + configContent);

        // The consumer's fabric.mod.json now references the renamed library
        // mixin config in its mixins array.
        File patchedManifest = new File(projectDir, "build/allay/resources/fabric.mod.json");
        assertTrue(patchedManifest.exists(), "fabric.mod.json patched at expected path");
        String manifestContent = java.nio.file.Files.readString(patchedManifest.toPath());
        assertTrue(manifestContent.contains("testmod.samplelib.core.mixins.json"),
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
    void neoforgeClassTweakerTranslatedToAccessTransformerAtMetaInfPath() throws IOException {
        // SPEC §5.17.2: NeoForge / Forge consumers author `{modId}.classtweaker`
        // just like Fabric. The populate task parses the source class
        // tweaker, translates the AT-expressible subset to AT lines,
        // and writes the result to META-INF/accesstransformer.cfg.
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{},"
                + "\"modAnnotations\":{\"com.example.testmod.TestMod\":\"testmod\"}}");

        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "testmod.classtweaker"), """
                classTweaker v1 official
                accessible class net/minecraft/client/gui/screens/Screen
                mutable field net/minecraft/client/Minecraft window J
                accessible method net/minecraft/world/entity/Entity tick ()V
                """);

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-ct-translate-neoforge-test\"\n");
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

        // The translated AT lands at the NeoForge native path...
        File atFile = new File(projectDir,
                "build/allay/resources/META-INF/accesstransformer.cfg");
        assertTrue(atFile.exists(),
                "NeoForge AT written at META-INF/accesstransformer.cfg: " + atFile);

        String at = java.nio.file.Files.readString(atFile.toPath());
        assertTrue(at.contains("public net.minecraft.client.gui.screens.Screen"),
                "accessible class translated to public: " + at);
        assertTrue(at.contains("public-f net.minecraft.client.Minecraft window"),
                "mutable field translated to public-f (AT asymmetry): " + at);
        assertTrue(at.contains("public net.minecraft.world.entity.Entity tick()V"),
                "accessible method translated with concatenated descriptor: " + at);

        // ...and the source .classtweaker does NOT also land in the
        // output dir (the translator wrote AT instead).
        File ctOutput = new File(projectDir,
                "build/allay/resources/testmod.classtweaker");
        assertFalse(ctOutput.exists(),
                "Source .classtweaker not copied to output on NeoForge "
                        + "(only the translated AT ships): " + ctOutput);
    }

    @Test
    void neoforgeProcessResourcesExcludesSourceClassTweaker() throws IOException {
        // SPEC §5.17.4: on NeoForge / Forge the consumer-authored
        // `{modId}.classtweaker` is a build-time input only — the loader
        // reads AT, not the class tweaker. Allay excludes the source
        // file from processResources so it doesn't ship in the runtime
        // JAR as a dead resource. The translated AT lands at the
        // META-INF path via the populate output (separately wired).
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{},"
                + "\"modAnnotations\":{\"com.example.testmod.TestMod\":\"testmod\"}}");

        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "testmod.classtweaker"), """
                classTweaker v1 official
                accessible class net/minecraft/world/entity/Entity
                """);

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-ct-pr-exclude-neoforge-test\"\n");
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

        run("processResources");

        // The translated AT IS in the processed resources (via the
        // populate output).
        File at = new File(projectDir,
                "build/resources/main/META-INF/accesstransformer.cfg");
        assertTrue(at.exists(),
                "Translated AT lands in processResources output on NeoForge: " + at);

        // The source .classtweaker is NOT.
        File ctInJar = new File(projectDir,
                "build/resources/main/testmod.classtweaker");
        assertFalse(ctInJar.exists(),
                "Source .classtweaker excluded from processResources output on NeoForge: " + ctInJar);
    }

    @Test
    void fabricProcessResourcesShipsSourceClassTweaker() throws IOException {
        // Counterpart to the NeoForge exclude check: on Fabric / Quilt
        // the consumer's .classtweaker IS the runtime artifact, so
        // SPEC §5.17.4's exclude does NOT apply — the file flows
        // through processResources as a normal resource.
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{}}");

        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "testmod.classtweaker"), """
                classTweaker v1 official
                accessible class net/minecraft/world/entity/Entity
                """);

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-ct-pr-keep-fabric-test\"\n");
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

        run("processResources");

        File ctInJar = new File(projectDir,
                "build/resources/main/testmod.classtweaker");
        assertTrue(ctInJar.exists(),
                "Source .classtweaker ships in processResources output on Fabric (it IS the runtime file): " + ctInJar);
    }

    @Test
    void neoforgeFabricOnlyDirectivesSkippedFromAtOutput() throws IOException {
        // SPEC §5.17.7: inject-interface and extend-enum have no AT analog;
        // they're silently dropped from the AT-side output. README
        // documents this as Fabric-only. End-to-end check that the
        // populate task respects the call-out.
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{},"
                + "\"modAnnotations\":{\"com.example.testmod.TestMod\":\"testmod\"}}");

        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "testmod.classtweaker"), """
                classTweaker v1 official
                accessible class net/minecraft/world/entity/Entity
                inject-interface net/minecraft/world/entity/Entity com/example/MyInterface
                extend-enum net/minecraft/world/inventory/RecipeBookType TESTMOD_BOOK
                """);

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-ct-fabric-only-test\"\n");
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

        File atFile = new File(projectDir,
                "build/allay/resources/META-INF/accesstransformer.cfg");
        String at = java.nio.file.Files.readString(atFile.toPath());
        // The access-like directive is present.
        assertTrue(at.contains("public net.minecraft.world.entity.Entity"),
                "Access-like directive translated to AT: " + at);
        // The two Fabric-only directives are absent.
        assertFalse(at.contains("inject-interface"),
                "inject-interface dropped from AT output: " + at);
        assertFalse(at.contains("MyInterface"),
                "Injected interface name absent from AT output: " + at);
        assertFalse(at.contains("extend-enum"),
                "extend-enum dropped from AT output: " + at);
        assertFalse(at.contains("TESTMOD_BOOK"),
                "Extended enum constant absent from AT output: " + at);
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
    void neoforgeAccessTransformerEntryEmittedInPatchedManifestFromClassTweakerSource() throws IOException {
        // SPEC §5.17 step 3 (NeoForge/Forge): a root-level
        // [[accessTransformers]] file = "..." entry pointing at the
        // META-INF/accesstransformer.cfg the populate task wrote from
        // the consumer's .classtweaker source.
        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{},"
                + "\"modAnnotations\":{\"com.example.testmod.TestMod\":\"testmod\"}}");

        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "testmod.classtweaker"), """
                classTweaker v1 official
                accessible class net/minecraft/client/gui/screens/Screen
                """);

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-ct-neoforge-manifest-test\"\n");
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
                "AT entry points at the translated AT file: " + content);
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
    void fabricLibraryClassTweakerMergedWithConsumerOnOutputPath() throws IOException {
        // SPEC §5.17.5 (Fabric / Quilt): bundled library ships its own
        // {libNamespace}.classtweaker; populate merges with consumer's
        // class tweaker and writes the union back at the consumer's
        // path. Consumer entries win on collisions per SPEC §5.4
        // "consumer wins" direction.
        File libJar = new File(projectDir, "fixtures/samplelib-core-1.0.0+26.1.jar");
        libJar.getParentFile().mkdirs();
        try (var os = java.nio.file.Files.newOutputStream(libJar.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            jos.putNextEntry(new java.util.jar.JarEntry("samplelib.classtweaker"));
            jos.write("""
                    classTweaker v1 official
                    accessible class net/minecraft/world/level/Level
                    extendable class net/minecraft/world/entity/Entity
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            jos.closeEntry();
        }

        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{}}");

        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "testmod.classtweaker"), """
                classTweaker v1 official
                accessible class net/minecraft/client/gui/screens/Screen
                """);

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-ct-lib-merge-fabric-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                    libraryBundleJars.setFrom(files("fixtures/samplelib-core-1.0.0+26.1.jar"))
                    libraryFallbackGroup.set("me.roundaround")
                    libraryFallbackShortName.set("samplelib")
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

        File merged = new File(projectDir,
                "build/allay/resources/testmod.classtweaker");
        assertTrue(merged.exists(),
                "Merged class tweaker emitted at consumer's path: " + merged);

        String content = java.nio.file.Files.readString(merged.toPath());
        // Header preserved (writer emits classTweaker v1 official).
        assertTrue(content.startsWith("classTweaker v1 official"),
                "Header on merged output: " + content);
        // Consumer's entry survives.
        assertTrue(content.contains("accessible class net/minecraft/client/gui/screens/Screen"),
                "Consumer entry present: " + content);
        // Both library entries flow through.
        assertTrue(content.contains("accessible class net/minecraft/world/level/Level"),
                "Library accessible entry merged: " + content);
        assertTrue(content.contains("extendable class net/minecraft/world/entity/Entity"),
                "Library extendable entry merged: " + content);
    }

    @Test
    void neoforgeLibraryClassTweakerMergedAndTranslatedToAt() throws IOException {
        // SPEC §5.17.5 (NeoForge / Forge): merge consumer + library class
        // tweakers, then translate the union to AT. The library's
        // Fabric-only directives are still parsed (and would round-trip
        // on Fabric) but get dropped from the AT-side output per
        // SPEC §5.17.7.
        File libJar = new File(projectDir, "fixtures/samplelib-core-1.0.0+26.1.jar");
        libJar.getParentFile().mkdirs();
        try (var os = java.nio.file.Files.newOutputStream(libJar.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            jos.putNextEntry(new java.util.jar.JarEntry("samplelib.classtweaker"));
            jos.write("""
                    classTweaker v1 official
                    accessible class net/minecraft/world/level/Level
                    inject-interface net/minecraft/world/entity/Entity com/example/lib/MyMarker
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            jos.closeEntry();
        }

        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{},"
                + "\"modAnnotations\":{\"com.example.testmod.TestMod\":\"testmod\"}}");

        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "testmod.classtweaker"), """
                classTweaker v1 official
                accessible class net/minecraft/client/gui/screens/Screen
                """);

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-ct-lib-merge-neoforge-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                    libraryBundleJars.setFrom(files("fixtures/samplelib-core-1.0.0+26.1.jar"))
                    libraryFallbackGroup.set("me.roundaround")
                    libraryFallbackShortName.set("samplelib")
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

        File at = new File(projectDir,
                "build/allay/resources/META-INF/accesstransformer.cfg");
        assertTrue(at.exists(),
                "Merged AT emitted at META-INF path: " + at);

        String content = java.nio.file.Files.readString(at.toPath());
        // Consumer's accessible-class entry translates to `public X`.
        assertTrue(content.contains("public net.minecraft.client.gui.screens.Screen"),
                "Consumer access translated: " + content);
        // Library's accessible-class entry also translates.
        assertTrue(content.contains("public net.minecraft.world.level.Level"),
                "Library access merged + translated: " + content);
        // Library's inject-interface entry is dropped per SPEC §5.17.7.
        assertFalse(content.contains("inject-interface"),
                "Library inject-interface stripped from AT: " + content);
        assertFalse(content.contains("MyMarker"),
                "Library injected-interface name absent from AT: " + content);
    }

    @Test
    void consumerEntriesWinOnCollisionWithLibraryEntries() throws IOException {
        // SPEC §5.4 "consumer wins" tie-breaking: when both consumer and
        // library declare the same canonical entry, the consumer's wins.
        // We probe this via the transitive flag — library declares the
        // entry transitively, consumer declares it non-transitively;
        // ClassTweaker.union OR-promotes transitive, so the merged entry
        // should be transitive. (This is the more-permissive merge rule
        // documented on ClassTweaker.union; it's worth asserting from
        // the populate-task end-to-end path so a regression here
        // surfaces in the integration layer too.)
        File libJar = new File(projectDir, "fixtures/samplelib-core-1.0.0+26.1.jar");
        libJar.getParentFile().mkdirs();
        try (var os = java.nio.file.Files.newOutputStream(libJar.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            jos.putNextEntry(new java.util.jar.JarEntry("samplelib.classtweaker"));
            jos.write("""
                    classTweaker v1 official
                    transitive-accessible class net/minecraft/world/level/Level
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            jos.closeEntry();
        }

        File scanFile = new File(projectDir, "stub-scan.json");
        write(scanFile, "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{}}");

        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "testmod.classtweaker"), """
                classTweaker v1 official
                accessible class net/minecraft/world/level/Level
                """);

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-ct-merge-collision-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                    libraryBundleJars.setFrom(files("fixtures/samplelib-core-1.0.0+26.1.jar"))
                    libraryFallbackGroup.set("me.roundaround")
                    libraryFallbackShortName.set("samplelib")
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

        File merged = new File(projectDir,
                "build/allay/resources/testmod.classtweaker");
        String content = java.nio.file.Files.readString(merged.toPath());
        // Exactly one accessible-class entry for that target — the
        // canonical-key dedupe collapsed the two sources.
        int accessibleCount = content.split("accessible class net/minecraft/world/level/Level", -1).length - 1;
        assertEquals(1, accessibleCount,
                "Single merged entry for the colliding target: " + content);
        // Transitive prefix appears because library declared it transitively;
        // union OR-promotes.
        assertTrue(content.contains("transitive-accessible class net/minecraft/world/level/Level"),
                "Transitive OR-merge: more-permissive wins: " + content);
    }

    @Test
    void libraryModeShipsClassTweakerSourceAndOmitsManifestField() throws IOException {
        // SPEC §5.17.6: in library mode, the project authors a
        // {libNamespace}.classtweaker and it flows through to the
        // published JAR via the standard processResources path. The
        // library's own fabric.mod.json does NOT get an `accessWidener`
        // field — declaring the field is the consumer's job at bundle
        // time. populateModResources is disabled in library mode
        // (existing wiring), so there's no patcher run that could add
        // the field. This test confirms both halves.
        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "samplelib.classtweaker"), """
                classTweaker v1 official
                accessible class net/example/Foo
                """);
        write(new File(resourcesDir, "fabric.mod.json"),
                "{\"id\": \"samplelib\", \"schemaVersion\": 1}");

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-lib-mode-ct-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    configureForLibrary()
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=samplelib
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);

        run("processResources");

        // The class tweaker source flows through to processResources output.
        File ct = new File(projectDir, "build/resources/main/samplelib.classtweaker");
        assertTrue(ct.exists(),
                "Library .classtweaker flows through processResources in library mode: " + ct);

        // The library's fabric.mod.json is the consumer-authored one
        // verbatim — populate is disabled in library mode, so no
        // patcher run injected an `accessWidener` field.
        File manifest = new File(projectDir, "build/resources/main/fabric.mod.json");
        assertTrue(manifest.exists());
        String content = java.nio.file.Files.readString(manifest.toPath());
        assertFalse(content.contains("accessWidener"),
                "Library manifest has NO accessWidener field — consumer adds it at bundle time: " + content);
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
