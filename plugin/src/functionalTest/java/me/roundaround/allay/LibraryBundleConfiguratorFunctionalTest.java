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
 * <p>The {@code {libId}Bundle} configuration must be created at plugin-
 * apply time when the consumer sets the {@code library_id} property
 * (SPEC §3.2), so the consumer's {@code dependencies { fooBundle(...) }}
 * block in the build script body has a configuration to resolve against.
 * The legacy {@code modules}/{@code moduleDependencies} DSL fields still
 * populate the configuration in afterEvaluate (transitional path; will
 * be removed in A5).
 */
class LibraryBundleConfiguratorFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void noBundleConfigWhenLibraryIdNotSet() throws IOException {
        writeBuild("""
                tasks.register("printBundle") {
                    val byName = configurations.findByName("roundalibBundle")
                    doLast { println("BUNDLE: " + (byName?.name ?: "<missing>")) }
                }
                """);
        writeGradleProperties("");

        String out = run("printBundle").getOutput();
        assertTrue(out.contains("BUNDLE: <missing>"),
                "No bundle config created when library_id is unset: " + out);
    }

    @Test
    void bundleConfigEagerlyCreatedWhenLibraryIdSet() throws IOException {
        // Eager creation gates on the library_id property — the
        // {libId}Bundle configuration must exist at plugin-apply (before
        // afterEvaluate) so the consumer's dependencies { fooBundle(...) }
        // block resolves against an existing configuration.
        writeBuild("""
                tasks.register("printBundle") {
                    val byName = configurations.findByName("roundalibBundle")
                    val sources = configurations.findByName("roundalibBundleSources")
                    doLast {
                        println("BUNDLE: " + (byName?.name ?: "<missing>"))
                        println("SOURCES: " + (sources?.name ?: "<missing>"))
                    }
                }
                """);
        writeGradleProperties("library_id=me.roundaround:roundalib\n");

        String out = run("printBundle").getOutput();
        assertTrue(out.contains("BUNDLE: roundalibBundle"),
                "{libId}Bundle eagerly created when library_id is set: " + out);
        assertTrue(out.contains("SOURCES: roundalibBundleSources"),
                "Sources sibling also created eagerly: " + out);
    }

    @Test
    void bundleConfigEvenWhenLibraryDslIsEmpty() throws IOException {
        // The configuration exists as soon as library_id is set, even if
        // library.version / library.modules are unset — those control
        // whether the legacy population path activates, not whether the
        // configuration exists.
        writeBuild("""
                tasks.register("printBundle") {
                    val bundle = configurations.findByName("roundalibBundle")!!
                    doLast {
                        println("BUNDLE_PRESENT: " + (bundle != null))
                        println("BUNDLE_DEPS: " + bundle.dependencies.size)
                    }
                }
                """);
        writeGradleProperties("library_id=me.roundaround:roundalib\n");

        String out = run("printBundle").getOutput();
        assertTrue(out.contains("BUNDLE_PRESENT: true"));
        assertTrue(out.contains("BUNDLE_DEPS: 0"),
                "Configuration starts empty — no deps until consumer adds them or legacy path populates: " + out);
    }

    @Test
    void noBundleConfigInLibraryMode() throws IOException {
        // Configuration is still eagerly created (the project sets
        // library_id), but the BOM platform dep and per-loader
        // substitution are skipped in configureForLibrary() mode — the
        // project IS the library, it doesn't bundle itself.
        writeBuild("""
                allay {
                    configureForLibrary()
                    library {
                        version.set("1.0.0")
                    }
                }
                tasks.register("printBundle") {
                    val byName = configurations.findByName("roundalibBundle")
                    val deps = byName?.dependencies?.size ?: -1
                    doLast {
                        println("BUNDLE_PRESENT: " + (byName != null))
                        println("BUNDLE_DEPS: " + deps)
                    }
                }
                """);
        writeGradleProperties("library_id=me.roundaround:roundalib\n");

        String out = run("printBundle").getOutput();
        assertTrue(out.contains("BUNDLE_PRESENT: true"),
                "Eager creation runs regardless of library mode: " + out);
        assertTrue(out.contains("BUNDLE_DEPS: 0"),
                "library-mode projects don't bundle themselves — no BOM, no consumer deps: " + out);
    }

    @Test
    void bomPlatformDepAppearsOnBundleConfigWhenLibraryActive() throws IOException {
        // Allay should add me.roundaround:trove-bom:{V}+{MC} as a platform()
        // dep on troveBundle so consumer-declared per-module deps stay
        // version-less. Post-A5, isActive just needs library_id + version.
        writeBuild("""
                allay {
                    library {
                        version.set("5.0.0")
                    }
                }
                tasks.register("printPlatformDeps") {
                    val bundle = configurations.findByName("troveBundle")!!
                    val platforms = bundle.dependencies
                            .filter { it is org.gradle.api.artifacts.MinimalExternalModuleDependency
                                    || (it.name?.endsWith("-bom") ?: false) }
                            .map { "${it.group}:${it.name}:${it.version}" }
                    doLast { platforms.forEach { println("PLATFORM_DEP: " + it) } }
                }
                """);
        writeGradleProperties("library_id=me.roundaround:trove\n");

        String out = run("printPlatformDeps").getOutput();
        assertTrue(out.contains("PLATFORM_DEP: me.roundaround:trove-bom:5.0.0+26.1"),
                "BOM platform dep added with {libId}-bom:{version}+{mc} coord: " + out);
    }

    @Test
    void noBomPlatformDepWhenVersionUnset() throws IOException {
        // Without a version, isActive returns false → no BOM dep, no
        // perLoader substitution, generateBundleInfo / shadowJar stay
        // disabled. The {libId}Bundle config still exists from the
        // library_id property; it just has no platform dep.
        writeBuild("""
                tasks.register("printPlatformDeps") {
                    val bundle = configurations.findByName("troveBundle")!!
                    val deps = bundle.dependencies.map { "${it.group}:${it.name}:${it.version}" }
                    doLast { deps.forEach { println("DEP: " + it) } }
                }
                """);
        writeGradleProperties("library_id=me.roundaround:trove\n");

        String out = run("printPlatformDeps").getOutput();
        assertFalse(out.contains("trove-bom"),
                "No BOM dep when library.version is unset: " + out);
    }

    @Test
    void perLoaderSubstitutionRewritesUnPrefixedConsumerDepToActiveLoaderForm() throws IOException {
        // Set up a fixture maven repo containing ONLY the loader-prefixed
        // artifact (trove-fabric-core). The legacy modules.set(...) path
        // pre-prefixes its coord, so it resolves fine. The interesting
        // dep is the unprefixed consumer-declared one below — without
        // Allay's perLoader substitution rule, `me.roundaround:trove-core`
        // wouldn't resolve (the fixture repo has no such artifact).
        File libDir = new File(projectDir,
                "fixture-repo/me/roundaround/trove-fabric-core/5.0.0+26.1");
        libDir.mkdirs();
        File libJar = new File(libDir, "trove-fabric-core-5.0.0+26.1.jar");
        try (var os = java.nio.file.Files.newOutputStream(libJar.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            putEntry(jos, "me/roundaround/trove/core/Marker.class",
                    synthesizeEmptyClass("me/roundaround/trove/core/Marker"));
        }
        write(new File(libDir, "trove-fabric-core-5.0.0+26.1.pom"),
                stubPom("trove-fabric-core", "5.0.0+26.1", "jar"));

        // BOM stub — A2's platform() dep resolves against this.
        File bomDir = new File(projectDir,
                "fixture-repo/me/roundaround/trove-bom/5.0.0+26.1");
        bomDir.mkdirs();
        write(new File(bomDir, "trove-bom-5.0.0+26.1.pom"),
                stubBomPom("trove", "5.0.0+26.1"));

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-perloader-substitution-test\"\n");
        // Build script: opt into library bundling via the legacy path
        // (modules=core + perLoader=true → legacy adds trove-fabric-core
        // pre-prefixed). Then ALSO add a consumer-declared troveBundle
        // dep using the unprefixed form. The substitution rule rewrites
        // it to trove-fabric-core at resolution time — both deps collide
        // on the same artifact and the fixture repo serves it.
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

                allay {
                    library {
                        version.set("5.0.0")
                        perLoader.set(true)
                    }
                }

                dependencies {
                    // Loader-portable form. Allay's perLoader substitution
                    // rule rewrites this to me.roundaround:trove-fabric-core
                    // at resolution time.
                    "troveBundle"("me.roundaround:trove-core:5.0.0+26.1")
                }

                tasks.register("printResolvedFiles") {
                    val bundle = configurations.named("troveBundle").get()
                    doLast {
                        bundle.files.forEach { println("RESOLVED: " + it.name) }
                    }
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                library_id=me.roundaround:trove
                """);

        String out = run("printResolvedFiles").getOutput();
        assertTrue(out.contains("RESOLVED: trove-fabric-core-5.0.0+26.1.jar"),
                "Substitution rule rewrote trove-core → trove-fabric-core at resolution: " + out);
        assertFalse(out.contains("RESOLVED: trove-core-5.0.0+26.1.jar"),
                "Unprefixed form does not appear post-substitution: " + out);
    }

    @Test
    void bundleExtendsCompileAndRuntimeAndTestClasspaths() throws IOException {
        // A8 step 1: {libId}Bundle must feed compileClasspath + runtimeClasspath
        // + their test siblings so consumer source that references library
        // types compiles. Pre-A8, the bundle was a Shadow-only resolution sink;
        // examplemod's common source set referencing me.roundaround.trove.*
        // failed compileJava on all three loaders even though the bundle
        // resolved correctly. The introspection check below is the unit-level
        // regression marker; the load-bearing end-to-end (a real consumer
        // build with library-typed source compiling cleanly) is M5.
        writeBuild("""
                allay {
                    library {
                        version.set("5.0.0")
                    }
                }
                tasks.register("printExtensions") {
                    val bundle = configurations.named("troveBundle").get()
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
        writeGradleProperties("library_id=me.roundaround:trove\n");

        String out = run("printExtensions").getOutput();
        assertTrue(out.contains("CC_EXTENDS_BUNDLE: true"),
                "compileClasspath extendsFrom troveBundle: " + out);
        assertTrue(out.contains("RC_EXTENDS_BUNDLE: true"),
                "runtimeClasspath extendsFrom troveBundle: " + out);
        assertTrue(out.contains("TCC_EXTENDS_BUNDLE: true"),
                "testCompileClasspath extendsFrom troveBundle: " + out);
        assertTrue(out.contains("TRC_EXTENDS_BUNDLE: true"),
                "testRuntimeClasspath extendsFrom troveBundle: " + out);
    }

    @Test
    void perLoaderSubstitutionAndBomVersionFillInApplyOnCompileClasspath() throws IOException {
        // A8 steps 2 + 3: the per-loader substitution rule has to be registered
        // on every resolution site (not just bundle), AND useTarget(...) needs
        // a fully-specified G:A:V so version-less consumer coords get the BOM's
        // own version (library.version + "+" + minecraft_version) filled in.
        //
        // Failure modes captured pre-A8:
        //   - With substitution only on bundle: compileClasspath sees the bare
        //     coord (rule never fires) → "Could not find me.roundaround:trove-config-gui:"
        //   - With substitution registered on compileClasspath but useTarget
        //     called with a 2-segment string: → "Invalid format:
        //     'me.roundaround:trove-fabric-core'. Group, name and version
        //     cannot be empty"
        //
        // Same fixture shape as
        // perLoaderSubstitutionRewritesUnPrefixedConsumerDepToActiveLoaderForm
        // (trove-fabric-core JAR + trove-bom POM), but we probe compileClasspath
        // instead of troveBundle. The lenient artifact view lets non-trove deps
        // (jetbrains annotations, allay-api, fabric-loader) fail to resolve in
        // this isolated test env without failing the whole probe — the only
        // file we care about is the substituted trove artifact.
        File libDir = new File(projectDir,
                "fixture-repo/me/roundaround/trove-fabric-core/5.0.0+26.1");
        libDir.mkdirs();
        File libJar = new File(libDir, "trove-fabric-core-5.0.0+26.1.jar");
        try (var os = java.nio.file.Files.newOutputStream(libJar.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            putEntry(jos, "me/roundaround/trove/core/Marker.class",
                    synthesizeEmptyClass("me/roundaround/trove/core/Marker"));
        }
        write(new File(libDir, "trove-fabric-core-5.0.0+26.1.pom"),
                stubPom("trove-fabric-core", "5.0.0+26.1", "jar"));

        File bomDir = new File(projectDir,
                "fixture-repo/me/roundaround/trove-bom/5.0.0+26.1");
        bomDir.mkdirs();
        write(new File(bomDir, "trove-bom-5.0.0+26.1.pom"),
                stubBomPom("trove", "5.0.0+26.1"));

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-cc-substitution-test\"\n");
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

                allay {
                    library {
                        version.set("5.0.0")
                        perLoader.set(true)
                    }
                }

                dependencies {
                    // Version-less form — the BOM-managed path. A8 step 3 fills
                    // in 5.0.0+26.1 at substitution time so useTarget(...) sees
                    // a fully-specified G:A:V.
                    "troveBundle"("me.roundaround:trove-core")
                }

                tasks.register("probeCompileClasspath") {
                    val view = configurations.named("compileClasspath").get()
                            .incoming.artifactView { lenient(true) }.files
                    doLast {
                        view.forEach { println("CC_FILE: " + it.name) }
                    }
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                library_id=me.roundaround:trove
                """);

        String out = run("probeCompileClasspath").getOutput();
        assertTrue(out.contains("CC_FILE: trove-fabric-core-5.0.0+26.1.jar"),
                "compileClasspath resolves the substituted + BOM-versioned trove-fabric-core artifact: " + out);
        assertFalse(out.contains("CC_FILE: trove-core-5.0.0+26.1.jar"),
                "Unprefixed form does not appear post-substitution on compileClasspath: " + out);
        assertFalse(out.contains("CC_FILE: trove-core-.jar"),
                "Version-less artifact name does not appear (BOM-managed version filled in): " + out);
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
                "generateBundleInfo registered but disabled when library_id is unset: " + out);
    }

    @Test
    void generateBundleInfoTaskDisabledInLibraryMode() throws IOException {
        writeBuild("""
                allay {
                    configureForLibrary()
                    library {
                        version.set("1.0.0")
                    }
                }
                tasks.register("printState") {
                    val task = tasks.named("generateBundleInfo")
                    doLast { println("ENABLED: " + task.get().enabled) }
                }
                """);
        writeGradleProperties("library_id=me.roundaround:roundalib\n");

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
                    }
                }
                """);
        writeGradleProperties("library_id=me.roundaround:roundalib\n");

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
    void generateBundleInfoHonorsAlternativeLibraryIdentity() throws IOException {
        writeBuild("""
                allay {
                    library {
                        version.set("0.2.0")
                    }
                }
                """);
        writeGradleProperties("library_id=me.roundaround:trove\n");

        run("generateBundleInfo");

        File generated = new File(projectDir,
                "build/generated/sources/java/bundle-info/me/roundaround/trove/gen/BundleInfo.java");
        assertTrue(generated.exists(),
                "Trove namespace honored: " + generated);
    }

    @Test
    void shadowJarRegisteredButDisabledWhenLibraryInactive() throws IOException {
        // Shadow is applied at plugin-apply time so build scripts can reference
        // shadowJar via tasks.named at config time. When bundling isn't active,
        // the task is registered but disabled — produces nothing on assemble.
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
        assertTrue(out.contains("SHADOW_PRESENT: true"),
                "shadowJar registered (Shadow applied at plugin-apply): " + out);
        assertTrue(out.contains("SHADOW_ENABLED: false"),
                "shadowJar disabled when library_id unset: " + out);
    }

    @Test
    void libraryModeKeepsStandardJarEnabledAndDisablesEverythingBundlingSpecific() throws IOException {
        // SPEC §4.5 / Phase 11f: when configureForLibrary() is set, the project
        // IS the library — standard `jar` stays enabled (the library publishes
        // a normal JAR), and every bundling-specific task is disabled.
        writeBuild("""
                allay {
                    configureForLibrary()
                    library {
                        version.set("1.0.0")
                    }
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
        writeGradleProperties("library_id=me.roundaround:roundalib\n");

        String out = run("printAllStates").getOutput();
        assertTrue(out.contains("JAR: true"),
                "Standard jar STAYS enabled in library mode (library publishes a normal jar): " + out);
        assertTrue(out.contains("SHADOW: false"),
                "shadowJar disabled in library mode (the project IS the library — doesn't bundle itself): " + out);
        assertTrue(out.contains("GEN_BUNDLE_INFO: false"),
                "generateBundleInfo disabled in library mode (library doesn't generate per-consumer info): " + out);
        assertTrue(out.contains("POPULATE: false"),
                "populateModResources disabled in library mode (library ships hand-authored resources): " + out);
        assertTrue(out.contains("GEN_CONSTANTS: false"),
                "generateConstants disabled in library mode (library uses its own runtime info): " + out);
    }

    @Test
    void shadowJarDisabledInLibraryMode() throws IOException {
        writeBuild("""
                allay {
                    configureForLibrary()
                    library {
                        version.set("1.0.0")
                    }
                }
                tasks.register("printState") {
                    val shadow = tasks.named("shadowJar")
                    doLast { println("SHADOW_ENABLED: " + shadow.get().enabled) }
                }
                """);
        writeGradleProperties("library_id=me.roundaround:roundalib\n");

        String out = run("printState").getOutput();
        assertTrue(out.contains("SHADOW_ENABLED: false"),
                "library-mode projects don't bundle themselves — shadowJar disabled: " + out);
    }

    @Test
    void shadowJarEnabledWhenLibraryActiveAndStandardJarDisabled() throws IOException {
        writeBuild("""
                allay {
                    library {
                        version.set("1.0.0")
                    }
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
        writeGradleProperties("library_id=me.roundaround:roundalib\n");

        String out = run("printState").getOutput();
        assertTrue(out.contains("SHADOW_ENABLED: true"),
                "shadowJar enabled when library is active: " + out);
        assertTrue(out.contains("SHADOW_CLASSIFIER: \n") || out.contains("SHADOW_CLASSIFIER: "),
                "shadowJar's archive classifier is empty (it IS the canonical artifact): " + out);
        assertFalse(out.contains("SHADOW_CLASSIFIER: shadow"),
                "Default Shadow classifier 'shadow' overridden: " + out);
        assertFalse(out.contains("SHADOW_CLASSIFIER: all"),
                "Default Shadow classifier 'all' overridden: " + out);
        assertTrue(out.contains("JAR_ENABLED: false"),
                "Standard jar disabled when shadowJar takes over: " + out);
        assertTrue(out.contains("ASSEMBLE_DEPS: ") && out.contains("shadowJar"),
                "assemble depends on shadowJar: " + out);
    }

    @Test
    void shadowJarRelocatesLibraryClassesAndExcludesLangPlusManifest() throws IOException {
        // Build a fixture library JAR carrying:
        //   - A trivial library .class under the library namespace
        //   - assets/roundalib/lang/en_us.json (must be excluded — already merged)
        //   - core.mixins.json (must be excluded — already extracted by 11d)
        //   - fabric.mod.json (must be excluded — consumer's is canonical)
        //   - me/roundaround/roundalib/gen/BundleInfo.class (must be excluded — replaced)
        //
        // Maven layout (rather than flatDir) so a stub BOM POM can be served
        // alongside the JAR — Allay adds the BOM as a platform() dep on the
        // bundle config, and platform() resolution requires a real POM.
        File libDir = new File(projectDir, "fixture-repo/me/roundaround/roundalib-core/1.0.0+26.1");
        libDir.mkdirs();
        File libJar = new File(libDir, "roundalib-core-1.0.0+26.1.jar");
        try (var os = java.nio.file.Files.newOutputStream(libJar.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            // Real .class file synthesis with ASM — Shadow rejects fake CAFEBABE
            // magic at parse time when applying relocations.
            putEntry(jos, "me/roundaround/roundalib/core/Foo.class",
                    synthesizeEmptyClass("me/roundaround/roundalib/core/Foo"));
            putEntry(jos, "me/roundaround/roundalib/gen/BundleInfo.class",
                    synthesizeEmptyClass("me/roundaround/roundalib/gen/BundleInfo"));
            putEntry(jos, "assets/roundalib/lang/en_us.json", "{\"library.entry\": \"v\"}");
            putEntry(jos, "assets/roundalib/textures/icon.png", new byte[]{1, 2, 3});
            putEntry(jos, "core.mixins.json",
                    "{\"package\": \"me.roundaround.roundalib.core.mixin\"}");
            putEntry(jos, "fabric.mod.json", "{\"id\": \"roundalib\"}");
            putEntry(jos, "META-INF/services/com.example.Service",
                    "me.roundaround.roundalib.core.FooImpl");
        }
        write(new File(libDir, "roundalib-core-1.0.0+26.1.pom"), stubPom("roundalib-core", "1.0.0+26.1", "jar"));

        // Stub BOM POM — pom-only artifact pinning the module version.
        File bomDir = new File(projectDir, "fixture-repo/me/roundaround/roundalib-bom/1.0.0+26.1");
        bomDir.mkdirs();
        write(new File(bomDir, "roundalib-bom-1.0.0+26.1.pom"), stubBomPom("roundalib", "1.0.0+26.1"));

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-shadow-test\"\n");
        // Provide a consumer-authored fabric.mod.json in src/main/resources
        // so the consumer-vs-library "first-seen wins" duplicate strategy
        // has both sides to choose between.
        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "fabric.mod.json"),
                "{\"id\": \"testmod\", \"schemaVersion\": 1}");

        write(new File(projectDir, "build.gradle.kts"), """
                import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

                plugins {
                    id("me.roundaround.allay")
                }

                repositories {
                    maven {
                        name = "fixture"
                        url = uri(file("fixture-repo"))
                    }
                }

                allay {
                    library {
                        version.set("1.0.0")
                    }
                }

                dependencies {
                    // Consumer-declared module dep — the bundle config's
                    // file list (which shadowJar reads) is populated entirely
                    // by these declarations post-A5.
                    "roundalibBundle"("me.roundaround:roundalib-core:1.0.0+26.1")
                }

                // Disable upstream tasks that need real game artifacts or
                // compilation, but keep processResources enabled so the
                // consumer-side fabric.mod.json reaches shadowJar.
                listOf("compileJava", "compileApiJava",
                       "processAnnotations", "populateModResources",
                       "fetchVersionManifest", "fetchVersionMetadata",
                       "fetchGameJars", "fetchAssetIndex", "fetchAssets",
                       "extractNatives", "resolveGameLibraries",
                       "generateConstants", "generateBundleInfo").forEach { name ->
                    tasks.findByName(name)?.enabled = false
                }

                tasks.named<ShadowJar>("shadowJar") {
                    setDependsOn(setOf("processResources"))
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                library_id=me.roundaround:roundalib
                """);

        run("shadowJar");

        File shadedJar = new File(projectDir, "build/libs/testmod-0.1.0+26.1.jar");
        assertTrue(shadedJar.exists(),
                "shadowJar produced the canonical primary artifact (no classifier): " + shadedJar);

        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(shadedJar)) {
            // Dump everything for context if any assertion below fails.
            StringBuilder allEntries = new StringBuilder();
            jar.stream().forEach(e -> allEntries.append("  ").append(e.getName()).append("\n"));

            // RELOCATED: library .class file moved to the consumer's namespace.
            assertTrue(jar.getEntry("com/example/testmod/roundalib/core/Foo.class") != null,
                    "Library .class relocated to {groupId}.{modId}.{libId} namespace.\nEntries:\n" + allEntries);
            assertTrue(jar.getEntry("me/roundaround/roundalib/core/Foo.class") == null,
                    "Original library .class no longer present at the unrelocated path");

            // EXCLUDED: library lang file (already merged via populateModResources).
            assertTrue(jar.getEntry("assets/roundalib/lang/en_us.json") == null,
                    "Library lang file excluded from shadowJar output");
            // EXCLUDED: library mixin config.
            assertTrue(jar.getEntry("core.mixins.json") == null,
                    "Library mixin config excluded from shadowJar output");
            // KEPT: consumer's fabric.mod.json wins on first-add.
            String fmj = new String(jar.getInputStream(jar.getEntry("fabric.mod.json"))
                    .readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(fmj.contains("\"id\": \"testmod\""),
                    "Consumer fabric.mod.json wins on duplicate path: " + fmj);
            assertFalse(fmj.contains("\"id\": \"roundalib\""),
                    "Library fabric.mod.json was duplicate and got excluded: " + fmj);
            // KEPT: relocated BundleInfo.
            assertTrue(jar.getEntry("me/roundaround/roundalib/gen/BundleInfo.class") == null,
                    "Library BundleInfo at unrelocated path no longer present");
            assertTrue(jar.getEntry("com/example/testmod/roundalib/gen/BundleInfo.class") != null,
                    "Library BundleInfo (only copy in this fixture) survives at the relocated FQN");

            // RESOURCE PATH REWRITE: assets/roundalib/textures/* → assets/testmod/textures/*
            assertTrue(jar.getEntry("assets/testmod/textures/icon.png") != null,
                    "Library asset path rewritten to consumer's namespace.\nEntries:\n" + allEntries);
            assertTrue(jar.getEntry("assets/roundalib/textures/icon.png") == null,
                    "Original library asset path no longer present");

            // mergeServiceFiles preserved + relocated content.
            String svc = new String(jar.getInputStream(jar.getEntry(
                    "META-INF/services/com.example.Service")).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8).trim();
            assertTrue(svc.contains("com.example.testmod.roundalib.core.FooImpl"),
                    "META-INF/services entry rewritten to relocated FQN: " + svc);

            // Allay-Plugin-Version manifest attribute set.
            String mf = new String(jar.getInputStream(jar.getEntry("META-INF/MANIFEST.MF"))
                    .readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(mf.contains("Allay-Plugin-Version:"),
                    "Allay-Plugin-Version attribute set on shadowJar: " + mf);
        }
    }

    @Test
    void shadowJarExcludesLibraryClassTweakerOriginalsWhileKeepingConsumerMergedOutput() throws IOException {
        // SPEC §5.17.5: library `{libNamespace}.classtweaker` files have
        // already been merged into the consumer's class tweaker by
        // populateModResources. The Shadow JAR must strip the library
        // originals so the final JAR contains only the consumer's merged
        // copy. Same Spec-predicate shape as the *.mixins.json exclude.
        //
        // This test is targeted at the Shadow exclude rule in
        // LibraryBundleConfigurator — it bypasses populateModResources
        // (which would also write its own consumer-side class tweaker;
        // we provide that file via src/main/resources/ instead) and runs
        // shadowJar in isolation. The exclude operates on the bundle's
        // file stream regardless of whether populate or processResources
        // produced the consumer side.
        File libDir = new File(projectDir, "fixture-repo/me/roundaround/roundalib-core/1.0.0+26.1");
        libDir.mkdirs();
        File libJar = new File(libDir, "roundalib-core-1.0.0+26.1.jar");
        try (var os = java.nio.file.Files.newOutputStream(libJar.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            putEntry(jos, "me/roundaround/roundalib/core/Foo.class",
                    synthesizeEmptyClass("me/roundaround/roundalib/core/Foo"));
            putEntry(jos, "roundalib.classtweaker",
                    "classTweaker v1 official\naccessible class net/example/Lib\n");
        }
        write(new File(libDir, "roundalib-core-1.0.0+26.1.pom"),
                stubPom("roundalib-core", "1.0.0+26.1", "jar"));

        File bomDir = new File(projectDir, "fixture-repo/me/roundaround/roundalib-bom/1.0.0+26.1");
        bomDir.mkdirs();
        write(new File(bomDir, "roundalib-bom-1.0.0+26.1.pom"),
                stubBomPom("roundalib", "1.0.0+26.1"));

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-shadow-ct-exclude-test\"\n");
        // Provide a consumer-authored .classtweaker so the {modId}.
        // prefix path is populated and the predicate has a "keep" case
        // to exercise alongside the "strip" case.
        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "testmod.classtweaker"),
                "classTweaker v1 official\naccessible class net/example/Consumer\n");

        write(new File(projectDir, "build.gradle.kts"), """
                import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

                plugins {
                    id("me.roundaround.allay")
                }

                repositories {
                    maven {
                        name = "fixture"
                        url = uri(file("fixture-repo"))
                    }
                }

                allay {
                    library {
                        version.set("1.0.0")
                    }
                }

                dependencies {
                    "roundalibBundle"("me.roundaround:roundalib-core:1.0.0+26.1")
                }

                listOf("compileJava", "compileApiJava",
                       "processAnnotations", "populateModResources",
                       "fetchVersionManifest", "fetchVersionMetadata",
                       "fetchGameJars", "fetchAssetIndex", "fetchAssets",
                       "extractNatives", "resolveGameLibraries",
                       "generateConstants", "generateBundleInfo").forEach { name ->
                    tasks.findByName(name)?.enabled = false
                }

                tasks.named<ShadowJar>("shadowJar") {
                    setDependsOn(setOf("processResources"))
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                library_id=me.roundaround:roundalib
                """);

        run("shadowJar");

        File shadedJar = new File(projectDir, "build/libs/testmod-0.1.0+26.1.jar");
        assertTrue(shadedJar.exists(), "shadowJar produced primary artifact: " + shadedJar);

        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(shadedJar)) {
            StringBuilder allEntries = new StringBuilder();
            jar.stream().forEach(e -> allEntries.append("  ").append(e.getName()).append("\n"));

            // The library's class tweaker (libNamespace-prefixed) is stripped.
            assertTrue(jar.getEntry("roundalib.classtweaker") == null,
                    "Library classtweaker excluded from shadowJar output.\nEntries:\n" + allEntries);
            // The consumer's class tweaker ({modId}.-prefixed) survives.
            assertTrue(jar.getEntry("testmod.classtweaker") != null,
                    "Consumer classtweaker survives the exclude.\nEntries:\n" + allEntries);
        }
    }

    @Test
    void endToEndConsumerBundlesLibraryClassTweakerMergesAndPatchesManifestAndStripsLibraryOriginal()
            throws IOException {
        // SPEC §5.17 P20.7 acceptance test — exercises the FULL
        // pipeline end-to-end on a Fabric consumer bundling a library:
        //
        // 1. populateModResources runs:
        //    - parses consumer `sampleconsumer.classtweaker`
        //    - parses library `samplelib.classtweaker` from the bundle JAR
        //    - unions (consumer wins on collisions)
        //    - writes merged `sampleconsumer.classtweaker` to populate output
        //    - patches the consumer's fabric.mod.json to add the
        //      `accessWidener` field
        // 2. processResources folds populate output (including the
        //    merged class tweaker + patched manifest) into the resources
        //    that shadowJar consumes.
        // 3. shadowJar runs:
        //    - bundles the library's classes + resources
        //    - excludes library `samplelib.classtweaker` per SPEC §5.17.5
        //
        // The shaded JAR asserted at the end has:
        //   - one `sampleconsumer.classtweaker` containing BOTH consumer and
        //     library entries
        //   - fabric.mod.json with `"accessWidener": "sampleconsumer.classtweaker"`
        //   - NO `samplelib.classtweaker`
        File libDir = new File(projectDir, "fixture-repo/com/example/samplelib-core/1.0.0+26.1");
        libDir.mkdirs();
        File libJar = new File(libDir, "samplelib-core-1.0.0+26.1.jar");
        try (var os = java.nio.file.Files.newOutputStream(libJar.toPath());
             var jos = new java.util.jar.JarOutputStream(os)) {
            putEntry(jos, "com/example/samplelib/Foo.class",
                    synthesizeEmptyClass("com/example/samplelib/Foo"));
            putEntry(jos, "samplelib.classtweaker",
                    "classTweaker v1 official\nextendable class net/example/Library\n");
            putEntry(jos, "fabric.mod.json", "{\"id\": \"samplelib\"}");
        }
        write(new File(libDir, "samplelib-core-1.0.0+26.1.pom"),
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">\n"
                        + "    <modelVersion>4.0.0</modelVersion>\n"
                        + "    <groupId>com.example</groupId>\n"
                        + "    <artifactId>samplelib-core</artifactId>\n"
                        + "    <version>1.0.0+26.1</version>\n"
                        + "    <packaging>jar</packaging>\n"
                        + "</project>\n");

        File bomDir = new File(projectDir, "fixture-repo/com/example/samplelib-bom/1.0.0+26.1");
        bomDir.mkdirs();
        write(new File(bomDir, "samplelib-bom-1.0.0+26.1.pom"),
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">\n"
                        + "    <modelVersion>4.0.0</modelVersion>\n"
                        + "    <groupId>com.example</groupId>\n"
                        + "    <artifactId>samplelib-bom</artifactId>\n"
                        + "    <version>1.0.0+26.1</version>\n"
                        + "    <packaging>pom</packaging>\n"
                        + "    <dependencyManagement><dependencies/></dependencyManagement>\n"
                        + "</project>\n");

        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-ct-e2e-test\"\n");

        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "sampleconsumer.classtweaker"),
                "classTweaker v1 official\naccessible class net/example/Consumer\n");
        write(new File(resourcesDir, "fabric.mod.json"),
                "{\"id\": \"sampleconsumer\", \"schemaVersion\": 1}");

        // Stub scan-result so populate's manifest patcher runs without
        // needing processAnnotations to have produced one.
        write(new File(projectDir, "stub-scan.json"),
                "{\"entrypoints\":{},\"mixins\":{},\"injectedInterfaces\":{}}");

        write(new File(projectDir, "build.gradle.kts"), """
                import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
                import me.roundaround.allay.resources.PopulateModResourcesTask

                plugins {
                    id("me.roundaround.allay")
                }

                repositories {
                    maven {
                        name = "fixture"
                        url = uri(file("fixture-repo"))
                    }
                }

                allay {
                    library {
                        version.set("1.0.0")
                    }
                }

                dependencies {
                    "samplelibBundle"("com.example:samplelib-core:1.0.0+26.1")
                }

                // Keep populateModResources enabled (we WANT it to run
                // the merge), but bypass its compileJava-tied deps and
                // feed it the stub scan result instead.
                tasks.named<PopulateModResourcesTask>("populateModResources") {
                    setDependsOn(emptySet<Any>())
                    scanResultFile.set(file("stub-scan.json"))
                }

                // Disable the network-dependent / compile-dependent
                // tasks. Keep populateModResources and processResources
                // alive — both are load-bearing for this end-to-end check.
                listOf("compileJava", "compileApiJava",
                       "processAnnotations",
                       "fetchVersionManifest", "fetchVersionMetadata",
                       "fetchGameJars", "fetchAssetIndex", "fetchAssets",
                       "extractNatives", "resolveGameLibraries",
                       "generateConstants", "generateBundleInfo").forEach { name ->
                    tasks.findByName(name)?.enabled = false
                }

                tasks.named<ShadowJar>("shadowJar") {
                    setDependsOn(setOf("processResources"))
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=sampleconsumer
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                library_id=com.example:samplelib
                """);

        run("shadowJar");

        File shadedJar = new File(projectDir, "build/libs/sampleconsumer-0.1.0+26.1.jar");
        assertTrue(shadedJar.exists(), "shadowJar produced primary artifact: " + shadedJar);

        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(shadedJar)) {
            StringBuilder allEntries = new StringBuilder();
            jar.stream().forEach(e -> allEntries.append("  ").append(e.getName()).append("\n"));

            // 1. Library original stripped.
            assertTrue(jar.getEntry("samplelib.classtweaker") == null,
                    "Library .classtweaker excluded from shadowJar.\nEntries:\n" + allEntries);

            // 2. Consumer-namespaced merged class tweaker present, with
            //    both consumer and library entries.
            java.util.zip.ZipEntry ctEntry = jar.getEntry("sampleconsumer.classtweaker");
            assertTrue(ctEntry != null,
                    "Merged consumer class tweaker present.\nEntries:\n" + allEntries);
            String ct = new String(jar.getInputStream(ctEntry).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(ct.startsWith("classTweaker v1 official"),
                    "Merged class tweaker has the canonical header: " + ct);
            assertTrue(ct.contains("accessible class net/example/Consumer"),
                    "Consumer entry survives merge: " + ct);
            assertTrue(ct.contains("extendable class net/example/Library"),
                    "Library entry merged into consumer output: " + ct);

            // 3. fabric.mod.json patched to point at the class tweaker.
            String fmj = new String(jar.getInputStream(jar.getEntry("fabric.mod.json"))
                    .readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(fmj.contains("\"accessWidener\": \"sampleconsumer.classtweaker\""),
                    "fabric.mod.json references the merged class tweaker: " + fmj);
        }
    }

    private static void putEntry(java.util.jar.JarOutputStream jos, String name, String content)
            throws IOException {
        jos.putNextEntry(new java.util.jar.JarEntry(name));
        jos.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        jos.closeEntry();
    }

    private static void putEntry(java.util.jar.JarOutputStream jos, String name, byte[] content)
            throws IOException {
        jos.putNextEntry(new java.util.jar.JarEntry(name));
        jos.write(content);
        jos.closeEntry();
    }

    /**
     * Minimal stub Maven POM for a JAR-packaged module artifact in the
     * {@code me.roundaround} group. Just enough metadata for Gradle to
     * resolve the dependency without complaining about a missing POM.
     */
    private static String stubPom(String artifactId, String version, String packaging) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>me.roundaround</groupId>
                    <artifactId>%s</artifactId>
                    <version>%s</version>
                    <packaging>%s</packaging>
                </project>
                """.formatted(artifactId, version, packaging);
    }

    /**
     * Minimal stub BOM POM (pom-only artifact, no JAR). Allay adds the BOM
     * as a {@code platform(...)} dep on the bundle config, so the file
     * MUST be a real Maven POM that Gradle can parse — flatDir won't do.
     */
    private static String stubBomPom(String libId, String version) {
        // dependencyManagement is intentionally empty here — the test
        // doesn't exercise version pinning, just ensures the BOM artifact
        // resolves so the platform() dep doesn't fail.
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>me.roundaround</groupId>
                    <artifactId>%s-bom</artifactId>
                    <version>%s</version>
                    <packaging>pom</packaging>
                    <dependencyManagement>
                        <dependencies/>
                    </dependencyManagement>
                </project>
                """.formatted(libId, version);
    }

    /**
     * Build a minimal but PARSE-VALID class file for the given internal name.
     */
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
