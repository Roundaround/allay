package me.roundaround.allay;

import me.roundaround.allay.versions.VersionDefaults;
import me.roundaround.allay.versions.VersionDefaultsCache;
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
 * Verifies the SPEC §5.3 (dependencies) and §5.2 (repositories) contracts
 * end-to-end. Each test sets up a consumer with a specific property
 * combination and inspects what Gradle reports — either via the standard
 * {@code dependencies} task (for declared coordinates) or via a tiny
 * inline {@code printRepos}/{@code printConfigs} task (for state that
 * {@code dependencies} doesn't expose).
 *
 * <p>Tests run with the plugin classpath injected by TestKit. The plugin
 * api jar dep declared at {@code me.roundaround:allay:<v>:api} resolves
 * from the user's real Maven Local because the smoke test
 * publishes there; if a future change breaks publish-to-local, the
 * tests here will fail with an unresolved-dep marker.
 */
class CompilationConfiguratorFunctionalTest {
    @TempDir
    File projectDir;

    // Dedicated Gradle user home for the latest-sentinel tests so the
    // seeded version cache lives at
    // {seededGradleUserHome}/caches/allay/versions/{mc}.json and the inner
    // build (pointed here via --gradle-user-home) reads it. Kept separate
    // from the user's real ~/.gradle so seeding stays hermetic.
    @TempDir
    File seededGradleUserHome;

    @Test
    void minimumConfigDeclaresOnlyAlwaysOnDeps() throws IOException {
        writeBuild("");
        writeGradleProperties("");

        String compileOnly = depsOf("compileOnly");
        String implementation = depsOf("implementation");
        String testImplementation = depsOf("testImplementation");
        String testCompileOnly = depsOf("testCompileOnly");

        assertTrue(compileOnly.contains("org.jetbrains:annotations"),
                "JetBrains annotations on compileOnly: " + compileOnly);
        assertTrue(compileOnly.contains("me.roundaround:allay:"),
                "Plugin api on compileOnly: " + compileOnly);
        assertTrue(testCompileOnly.contains("org.jetbrains:annotations"));
        assertTrue(testCompileOnly.contains("me.roundaround:allay:"));

        assertTrue(implementation.contains("net.fabricmc:fabric-loader:0.16.0"),
                "fabric-loader is unconditionally on implementation (it's the launcher entry point)");

        assertFalse(implementation.contains("net.fabricmc.fabric-api"));
        assertFalse(implementation.contains("com.terraformersmc:modmenu"));
        assertFalse(implementation.contains("com.ptsmods:devlogin"));
        assertFalse(testImplementation.contains("net.fabricmc:fabric-loader-junit"));
    }

    @Test
    void allOptionalsDeclareEveryConditionalDep() throws IOException {
        writeBuild("");
        writeGradleProperties("""
                fabric_version=0.100.0
                mod_menu_version=11.0.0
                init_loader_testing=true
                """);

        String implementation = depsOf("implementation");
        String testImplementation = depsOf("testImplementation");

        assertTrue(implementation.contains("net.fabricmc.fabric-api:fabric-api:0.100.0+26.1"),
                "fabric-api gets +mc-version appended when fabric_version doesn't already contain +: " + implementation);
        assertTrue(implementation.contains("com.terraformersmc:modmenu:11.0.0"));
        // DevLogin retired in favor of build-time auth (AL-032 / SPEC §5.12);
        // the on-classpath runtime mod is no longer wired.
        assertFalse(implementation.contains("com.ptsmods:devlogin"),
                "DevLogin runtime mod was retired in favor of :allayLogin + "
                        + ":runClientAuthenticated; should NOT appear on any classpath.");
        assertTrue(testImplementation.contains("net.fabricmc:fabric-loader-junit:0.16.0"));
    }

    @Test
    void neoforgeLoaderTestingWiresNeoforgeTestframework() throws IOException {
        writeBuild("");
        writeGradleProperties("""
                loader=neoforge
                loader_version=21.0.0
                init_loader_testing=true
                """);

        String testImplementation = depsOf("testImplementation");
        assertTrue(testImplementation.contains("net.neoforged:testframework:21.0.0"),
                "NeoForge consumers get net.neoforged:testframework on testImplementation: " + testImplementation);
        assertFalse(testImplementation.contains("net.fabricmc:fabric-loader-junit"),
                "Fabric harness must NOT appear on neoforge: " + testImplementation);
    }

    @Test
    void forgeLoaderTestingWiresForgeTestframework() throws IOException {
        writeBuild("");
        writeGradleProperties("""
                loader=forge
                loader_version=51.0.0
                init_loader_testing=true
                """);

        String testImplementation = depsOf("testImplementation");
        assertTrue(testImplementation.contains("net.minecraftforge:testframework:51.0.0"),
                "Forge consumers get net.minecraftforge:testframework on testImplementation: " + testImplementation);
    }

    @Test
    void modMenuCompileOnlyMovesModMenuToCompileOnlyConfiguration() throws IOException {
        writeBuild("");
        writeGradleProperties("""
                mod_menu_version=11.0.0
                mod_menu_compile_only=true
                """);

        String compileOnly = depsOf("compileOnly");
        String implementation = depsOf("implementation");

        assertTrue(compileOnly.contains("com.terraformersmc:modmenu:11.0.0"),
                "ModMenu should be on compileOnly when mod_menu_compile_only=true: " + compileOnly);
        assertFalse(implementation.contains("com.terraformersmc:modmenu"),
                "ModMenu should NOT be on implementation when mod_menu_compile_only=true: " + implementation);
    }

    @Test
    void fabricApiVersionWithPlusIsPassedThroughVerbatim() throws IOException {
        writeBuild("");
        writeGradleProperties("""
                fabric_version=0.99.0+26.0
                """);

        String implementation = depsOf("implementation");
        assertTrue(implementation.contains("net.fabricmc.fabric-api:fabric-api:0.99.0+26.0"),
                "Versions containing + should not be modified: " + implementation);
    }

    @Test
    void neoforgeLoaderSwapsLauncherDepAndSkipsFabricAddons() throws IOException {
        writeBuild("");
        writeGradleProperties("""
                loader=neoforge
                fabric_version=0.100.0
                mod_menu_version=11.0.0
                """);

        String implementation = depsOf("implementation");
        assertTrue(implementation.contains("net.neoforged:neoforge:0.16.0"),
                "loader=neoforge swaps launcher to net.neoforged:neoforge: " + implementation);
        assertFalse(implementation.contains("net.fabricmc:fabric-loader"),
                "loader=neoforge omits the Fabric launcher: " + implementation);
        assertFalse(implementation.contains("net.fabricmc.fabric-api:fabric-api"),
                "fabric-api ignored when loader=neoforge: " + implementation);
        assertFalse(implementation.contains("com.terraformersmc:modmenu"),
                "modmenu ignored when loader=neoforge: " + implementation);
        // DevLogin retired in AL-032 — no longer wired on any loader.
        assertFalse(implementation.contains("com.ptsmods:devlogin"),
                "DevLogin runtime mod is gone (build-time auth replaces it): " + implementation);
    }

    @Test
    void neoforgeRealVersionPullsUserdevLibrariesOntoImplementation() throws IOException {
        // Regression for BUG_NEOFORGE_FORGE_API_VARIANT_NOT_RESOLVED.md.
        // Plain implementation("net.neoforged:neoforge:V") only matches
        // variants under the implicit `net.neoforged:neoforge` capability,
        // which excludes modDevApiElements (capability
        // `net.neoforged:neoforge-dependencies`). To get FML, sponge-mixin,
        // the event bus, ASM, mixinextras, etc. on compileClasspath, Allay
        // reads the loader's -userdev.jar config.json and declares each
        // entry as its own implementation dep.
        //
        // Uses a real published NeoForge version because the path forces
        // resolution of the userdev classifier at config time. A stub
        // version would silently degrade to the empty-libraries fallback
        // and the test wouldn't actually verify anything.
        writeBuild("");
        writeGradleProperties("""
                loader=neoforge
                loader_version=26.1.2.36-beta
                """);

        String implementation = depsOf("implementation");
        assertTrue(implementation.contains("net.fabricmc:sponge-mixin"),
                "sponge-mixin (carries org.spongepowered.asm.mixin.*) declared on implementation: " + implementation);
        assertTrue(implementation.contains("net.neoforged.fancymodloader:loader"),
                "FML loader declared on implementation: " + implementation);
        assertTrue(implementation.contains("net.neoforged:bus"),
                "NeoForge event bus declared on implementation: " + implementation);
    }

    @Test
    void forgeLoaderSwapsLauncherToMinecraftforgeWithMcPrefixAndUniversalClassifier() throws IOException {
        // Two assertions stacked here:
        //  (a) `dependencies --configuration implementation` shows the
        //      module coord — Forge's published coord uses {mc}-{forge}
        //      (LoaderProfile.FORGE sets prefixVersionWithMinecraftVersion
        //      = true), so loader_version = 0.16.0 + minecraft_version =
        //      26.1 → 26.1-0.16.0.
        //  (b) The :universal classifier IS threaded onto the artifact
        //      — Gradle's dep-tree output strips classifiers (they're
        //      artifact metadata, not module metadata), so a `dependencies`
        //      probe alone misses this. The :universal classifier is
        //      required because the launcher coord's POM is
        //      <packaging>pom</packaging> with no <dependencies>; the
        //      actual Forge classes ship at that classifier (LoaderProfile.FORGE
        //      sets launcherClassifier = "universal"). Without it,
        //      CompileJava fails with "package net.minecraftforge.event
        //      does not exist" on any consumer that touches a Forge-event API.
        //
        //  Probe task inspects the implementation configuration's declared
        //  dependencies + their attached artifacts to assert classifier wiring.
        writeBuild("""
                tasks.register("printImplementationClassifiers") {
                    doLast {
                        configurations.named("implementation").get().dependencies.forEach { d ->
                            if (d is org.gradle.api.artifacts.ExternalModuleDependency) {
                                if (d.artifacts.isEmpty()) {
                                    println("DEP: " + d.group + ":" + d.name + ":" + d.version + " classifier=")
                                } else {
                                    d.artifacts.forEach { a ->
                                        println("DEP: " + d.group + ":" + d.name + ":" + d.version + " classifier=" + a.classifier)
                                    }
                                }
                            }
                        }
                    }
                }
                """);
        writeGradleProperties("loader=forge\n");

        String implementation = depsOf("implementation");
        assertTrue(implementation.contains("net.minecraftforge:forge:26.1-0.16.0"),
                "loader=forge swaps launcher to net.minecraftforge:forge with MC prefix: " + implementation);

        String out = run("printImplementationClassifiers").getOutput();
        assertTrue(out.contains("DEP: net.minecraftforge:forge:26.1-0.16.0 classifier=universal"),
                "Forge launcher dep carries :universal classifier (POM-only main artifact; "
                        + "the real classes live at this classifier): " + out);
    }

    @Test
    void unknownLoaderFailsWithListOfValidValues() throws IOException {
        writeBuild("");
        writeGradleProperties("loader=bogus\n");

        // Apply fails at config time when LoaderProfile.byId("bogus") throws.
        org.gradle.testkit.runner.BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments("help")
                .withProjectDir(projectDir)
                .buildAndFail();

        String out = result.getOutput();
        assertTrue(out.contains("bogus"), "Failure mentions the bad value: " + out);
        for (String valid : new String[]{"fabric", "neoforge", "forge"}) {
            assertTrue(out.contains(valid),
                    "Failure lists valid loader '" + valid + "': " + out);
        }
    }

    @Test
    void mavenCentralAlwaysRegistered() throws IOException {
        // SPEC §5.2: Maven Central is registered as a project repository
        // unconditionally. Without this, Allay's own JetBrains annotations
        // dependency fails to resolve, AND Fabric's installer-libraries
        // (sponge-mixin's Central transitives — Guava, Gson) fail too.
        // Originally registered with an exclusiveContent(org.jetbrains)
        // filter, but that became untenable when loader libraries surfaced
        // their Central transitives. See the addMavenCentral javadoc for
        // the full rationale.
        writeBuild("""
                tasks.register("printRepos") {
                    val descriptors = repositories.map { repo ->
                        if (repo is org.gradle.api.artifacts.repositories.MavenArtifactRepository) {
                            "${repo.name}@${repo.url}"
                        } else {
                            repo.name
                        }
                    }
                    doLast { descriptors.forEach { println("REPO: " + it) } }
                }
                """);
        writeGradleProperties("");

        String out = run("printRepos").getOutput();
        assertTrue(out.contains("repo.maven.apache.org/maven2") || out.contains("MavenRepo"),
                "Maven Central registered (under either name 'MavenRepo' or its default URL): " + out);
    }

    @Test
    void compileClasspathResolvesJetBrainsAnnotationsViaCentral() throws IOException {
        // End-to-end regression guard for the JETBRAINS_ANNOTATIONS_RESOLUTION fix:
        // a clean Allay-applied project must be able to resolve
        // org.jetbrains:annotations (the artifact Allay adds to compileOnly /
        // testCompileOnly) WITHOUT the consumer declaring repositories
        // themselves.
        writeBuild("""
                tasks.register("resolveJetbrains") {
                    val files = configurations.named("compileClasspath").get()
                            .resolvedConfiguration.resolvedArtifacts
                            .filter { it.moduleVersion.id.group == "org.jetbrains" }
                            .map { it.file.name }
                    doLast { files.forEach { println("RESOLVED: " + it) } }
                }
                """);
        writeGradleProperties("");

        String out = run("resolveJetbrains").getOutput();
        assertTrue(out.contains("RESOLVED: annotations-"),
                "JetBrains annotations JAR resolves via the unfiltered Central registration: " + out);
    }

    @Test
    void selfHostedMavenOptIn_loaderRepoSwapsPerLoader() throws IOException {
        writeBuild("""
                tasks.register("printRepos") {
                    val names = repositories.map { it.name }
                    doLast { names.forEach { println("REPO: " + it) } }
                }
                """);
        writeGradleProperties("");

        // No selfHostedMavenUrl set — the plugin no longer ships with a
        // single-tenant default URL, so the self-hosted Maven is absent (AL-006).
        String repos = run("printRepos").getOutput();
        assertFalse(repos.contains("REPO: SelfHostedMaven"),
                "Self-hosted Maven absent without selfHostedMavenUrl: " + repos);
        assertFalse(repos.contains("REPO: RoundaroundMaven"),
                "No hardcoded Roundaround Maven registration anymore: " + repos);
        assertTrue(repos.contains("REPO: FabricMC"),
                "FabricMC repo present when loader=fabric (default): " + repos);
        assertTrue(repos.contains("REPO: MojangLibraries"),
                "Mojang library Maven (libraries.minecraft.net) is registered loader-agnostic: " + repos);
        assertFalse(repos.contains("REPO: ModMenu"), "ModMenu repo absent when mod_menu_version unset: " + repos);

        // Opt into the self-hosted Maven by setting URL only — name picks up its default.
        writeGradleProperties("""
                selfHostedMavenUrl=https://maven.example.invalid/releases/
                """);
        repos = run("printRepos").getOutput();
        assertTrue(repos.contains("REPO: SelfHostedMaven"),
                "Self-hosted Maven registered when selfHostedMavenUrl set, with default name: " + repos);

        // Custom name overrides the default.
        writeGradleProperties("""
                selfHostedMavenName=MyOrgMaven
                selfHostedMavenUrl=https://maven.example.invalid/releases/
                """);
        repos = run("printRepos").getOutput();
        assertTrue(repos.contains("REPO: MyOrgMaven"),
                "selfHostedMavenName overrides the default: " + repos);

        // Switch to neoforge — loader repo dispatch swaps independently of the
        // self-hosted Maven knob.
        writeGradleProperties("loader=neoforge\n");
        repos = run("printRepos").getOutput();
        assertTrue(repos.contains("REPO: NeoForged"),
                "loader=neoforge registers NeoForged repo: " + repos);
        assertFalse(repos.contains("REPO: FabricMC"),
                "loader=neoforge omits FabricMC repo: " + repos);
        assertTrue(repos.contains("REPO: MojangLibraries"),
                "Mojang library Maven still present on neoforge — required for FML's "
                        + "transitive com.mojang:logging POM resolution: " + repos);

        // Now flip mod_menu_version on and verify ModMenu repo appears.
        writeGradleProperties("""
                mod_menu_version=11.0.0
                """);
        repos = run("printRepos").getOutput();
        assertTrue(repos.contains("REPO: ModMenu"), "ModMenu repo present when mod_menu_version set: " + repos);
    }

    @Test
    void libraryModeRoutesLauncherToCompileOnlyAndTestScopes() throws IOException {
        // SPEC §5.3.1: libraryMode() reroutes implementation-bound
        // deps to compileOnly + testCompileOnly + testRuntimeOnly so the
        // published POM stays clean of loader / userdev / game / mixin /
        // addon deps. compileOnly handles main compile; the test scopes
        // restore compile + runtime visibility within the library's own
        // tests (the main `compileOnly` bucket does not propagate to
        // either test configuration automatically).
        writeBuild("""
                allay {
                    libraryMode()
                }
                """);
        writeGradleProperties("");

        String compileOnly = depsOf("compileOnly");
        String testCompileOnly = depsOf("testCompileOnly");
        String testRuntimeOnly = depsOf("testRuntimeOnly");
        String implementation = depsOf("implementation");

        assertTrue(compileOnly.contains("net.fabricmc:fabric-loader:0.16.0"),
                "Library mode: launcher on compileOnly: " + compileOnly);
        assertTrue(testCompileOnly.contains("net.fabricmc:fabric-loader:0.16.0"),
                "Library mode: launcher on testCompileOnly: " + testCompileOnly);
        assertTrue(testRuntimeOnly.contains("net.fabricmc:fabric-loader:0.16.0"),
                "Library mode: launcher on testRuntimeOnly: " + testRuntimeOnly);
        assertFalse(implementation.contains("net.fabricmc:fabric-loader"),
                "Library mode: launcher NOT on implementation: " + implementation);
    }

    @Test
    void libraryModeRoutesAddonsToCompileOnlyAndTestScopes() throws IOException {
        // Same reroute applies to every loader-conditional main-scope dep:
        // Fabric API + ModMenu. The test-framework dep stays on
        // testImplementation (test scopes never reach the published POM, so
        // no override is needed there).
        writeBuild("""
                allay {
                    libraryMode()
                }
                """);
        writeGradleProperties("""
                fabric_version=0.100.0
                mod_menu_version=11.0.0
                init_loader_testing=true
                """);

        String compileOnly = depsOf("compileOnly");
        String testRuntimeOnly = depsOf("testRuntimeOnly");
        String implementation = depsOf("implementation");
        String testImplementation = depsOf("testImplementation");

        assertTrue(compileOnly.contains("net.fabricmc.fabric-api:fabric-api:0.100.0+26.1"),
                "Library mode: fabric-api on compileOnly: " + compileOnly);
        assertTrue(compileOnly.contains("com.terraformersmc:modmenu:11.0.0"),
                "Library mode: modmenu on compileOnly: " + compileOnly);
        assertTrue(testRuntimeOnly.contains("net.fabricmc.fabric-api:fabric-api:0.100.0+26.1"),
                "Library mode: fabric-api on testRuntimeOnly: " + testRuntimeOnly);
        assertTrue(testRuntimeOnly.contains("com.terraformersmc:modmenu:11.0.0"),
                "Library mode: modmenu on testRuntimeOnly: " + testRuntimeOnly);
        assertFalse(implementation.contains("net.fabricmc.fabric-api"),
                "Library mode: fabric-api NOT on implementation: " + implementation);
        assertFalse(implementation.contains("com.terraformersmc:modmenu"),
                "Library mode: modmenu NOT on implementation: " + implementation);
        assertTrue(testImplementation.contains("net.fabricmc:fabric-loader-junit:0.16.0"),
                "Library mode: test framework stays on testImplementation: " + testImplementation);
    }

    @Test
    void libraryModeOverridesModMenuCompileOnlyKnob() throws IOException {
        // mod_menu_compile_only is a consumer-facing toggle: when true,
        // ModMenu rides on compileOnly so it never lands on the consumer's
        // runtime classpath. Library mode forces the compileOnly path
        // (plus the test scopes) regardless — a library should never ship
        // ModMenu as a runtime dep on its POM, even when the consumer toggle
        // is false.
        writeBuild("""
                allay {
                    libraryMode()
                }
                """);
        writeGradleProperties("""
                mod_menu_version=11.0.0
                mod_menu_compile_only=false
                """);

        String compileOnly = depsOf("compileOnly");
        String testRuntimeOnly = depsOf("testRuntimeOnly");
        String implementation = depsOf("implementation");

        assertTrue(compileOnly.contains("com.terraformersmc:modmenu:11.0.0"),
                "Library mode overrides mod_menu_compile_only=false → compileOnly: " + compileOnly);
        assertTrue(testRuntimeOnly.contains("com.terraformersmc:modmenu:11.0.0"),
                "Library mode adds modmenu to testRuntimeOnly: " + testRuntimeOnly);
        assertFalse(implementation.contains("com.terraformersmc:modmenu"),
                "Library mode keeps modmenu off implementation regardless of toggle: " + implementation);
    }

    @Test
    void libraryModeFabricInstallerLibrariesRoutedToCompileOnly() throws IOException {
        // sponge-mixin and the Fabric installer's other libraries flow
        // through the same library-aware helper. The launcher resolves
        // a real Fabric loader JAR to read fabric-installer.json, so this
        // test requires network access — same constraint as
        // neoforgeRealVersionPullsUserdevLibrariesOntoImplementation above.
        writeBuild("""
                allay {
                    libraryMode()
                }
                """);
        writeGradleProperties("");

        String compileOnly = depsOf("compileOnly");
        String testRuntimeOnly = depsOf("testRuntimeOnly");
        String implementation = depsOf("implementation");

        assertTrue(compileOnly.contains("net.fabricmc:sponge-mixin"),
                "Library mode: sponge-mixin on compileOnly: " + compileOnly);
        assertTrue(testRuntimeOnly.contains("net.fabricmc:sponge-mixin"),
                "Library mode: sponge-mixin on testRuntimeOnly: " + testRuntimeOnly);
        assertFalse(implementation.contains("net.fabricmc:sponge-mixin"),
                "Library mode: sponge-mixin NOT on implementation: " + implementation);
    }

    @Test
    void libraryModePublishedPomExcludesLoaderAndAddonDeps() throws IOException {
        // End-to-end POM-hygiene check: generate the actual Maven POM the
        // `maven` publication would publish (from the `java` software
        // component, per PublishingConfigurator.wireArtifacts), and assert
        // none of the loader / addon coordinates appear. Sets stub Maven
        // credentials so CorePluginsConfigurator applies maven-publish.
        writeBuild("""
                allay {
                    libraryMode()
                }
                """);
        writeGradleProperties("""
                fabric_version=0.100.0
                mod_menu_version=11.0.0
                init_loader_testing=true
                selfHostedMavenUser=ci-stub
                selfHostedMavenPass=ci-stub
                """);

        run("generatePomFileForMavenPublication");
        File pomFile = new File(projectDir, "build/publications/maven/pom-default.xml");
        assertTrue(pomFile.exists(),
                "Generated POM at build/publications/maven/pom-default.xml");
        String pom = java.nio.file.Files.readString(pomFile.toPath());

        assertFalse(pom.contains("<artifactId>fabric-loader</artifactId>"),
                "POM excludes Fabric loader: " + pom);
        assertFalse(pom.contains("<artifactId>fabric-api</artifactId>"),
                "POM excludes Fabric API: " + pom);
        assertFalse(pom.contains("<artifactId>modmenu</artifactId>"),
                "POM excludes ModMenu: " + pom);
        assertFalse(pom.contains("<artifactId>devlogin</artifactId>"),
                "POM excludes DevLogin (which is no longer wired at all post-AL-032): " + pom);
        assertFalse(pom.contains("<artifactId>sponge-mixin</artifactId>"),
                "POM excludes sponge-mixin: " + pom);
    }

    @Test
    void libraryModeNeoforgePublishedPomExcludesUserdevLibraries() throws IOException {
        // The userdev-libraries path (NeoForge / Forge) flows through the
        // same library-aware helper. A real NeoForge version is required
        // to force userdev resolution at config time (a stub would silently
        // degrade to the empty-libraries fallback and the test wouldn't
        // verify the reroute).
        writeBuild("""
                allay {
                    libraryMode()
                }
                """);
        writeGradleProperties("""
                loader=neoforge
                loader_version=26.1.2.36-beta
                selfHostedMavenUser=ci-stub
                selfHostedMavenPass=ci-stub
                """);

        run("generatePomFileForMavenPublication");
        File pomFile = new File(projectDir, "build/publications/maven/pom-default.xml");
        assertTrue(pomFile.exists());
        String pom = java.nio.file.Files.readString(pomFile.toPath());

        assertFalse(pom.contains("<artifactId>neoforge</artifactId>"),
                "POM excludes NeoForge launcher: " + pom);
        assertFalse(pom.contains("<groupId>net.neoforged.fancymodloader</groupId>"),
                "POM excludes fancymodloader: " + pom);
        assertFalse(pom.contains("<artifactId>sponge-mixin</artifactId>"),
                "POM excludes sponge-mixin: " + pom);
        assertFalse(pom.contains("<artifactId>bus</artifactId>"),
                "POM excludes NeoForge event bus: " + pom);
    }

    @Test
    void latestSentinelResolvesAgainstVersionCache() throws IOException {
        // AL-010 (redesigned): when loader_version, fabric_version, or
        // mod_menu_version is set to the literal "latest", Allay resolves
        // each against the per-user version cache at
        // {gradleUserHome}/caches/allay/versions/{mc}.json — the file
        // :allayResolveVersions populates. There is no baked-in curated
        // table anymore; with no cache, plugin apply throws an actionable
        // "run allayResolveVersions" error. So this test SEEDS the cache
        // for MC 26.1 (via the production VersionDefaultsCache.write helper,
        // to avoid format drift) under a temp Gradle user home, points the
        // inner build at it with --gradle-user-home, and asserts the
        // rendered Maven coords on `implementation` reflect the seeded
        // values, not the literal sentinel.
        seedVersionCache("26.1",
                new VersionDefaults.VersionPairing(
                        new VersionDefaults.LoaderVersions("0.18.5", "26.1.2.41-beta", null),
                        "0.148.0+26.1.2",
                        "18.0.0-alpha.8"));

        writeBuild("");
        writeGradlePropertiesWithoutLoaderVersion("""
                loader_version=latest
                fabric_version=latest
                mod_menu_version=latest
                """);

        String implementation = depsOfWithSeededHome("implementation");
        assertTrue(implementation.contains("net.fabricmc:fabric-loader:0.18.5"),
                "loader_version=latest at MC 26.1 resolves to 0.18.5 via the version cache: " + implementation);
        assertTrue(implementation.contains("net.fabricmc.fabric-api:fabric-api:0.148.0+26.1.2"),
                "fabric_version=latest resolves to the cached Fabric API value: " + implementation);
        assertTrue(implementation.contains("com.terraformersmc:modmenu:18.0.0-alpha.8"),
                "mod_menu_version=latest resolves to the cached ModMenu value: " + implementation);
    }

    @Test
    void latestSentinelOnLoaderVersionRespectsActiveLoader() throws IOException {
        // The sentinel reads the `loader` property to pick the right
        // entry out of the cached pairing — loader=neoforge → the cache's
        // NeoForge loader version, not Fabric's. Seeds the same cache row
        // (which carries a neoforge value) under a temp Gradle user home
        // and points the inner build at it with --gradle-user-home.
        seedVersionCache("26.1",
                new VersionDefaults.VersionPairing(
                        new VersionDefaults.LoaderVersions("0.18.5", "26.1.2.41-beta", null),
                        "0.148.0+26.1.2",
                        "18.0.0-alpha.8"));

        writeBuild("");
        writeGradlePropertiesWithoutLoaderVersion("""
                loader=neoforge
                loader_version=latest
                """);

        String implementation = depsOfWithSeededHome("implementation");
        assertTrue(implementation.contains("net.neoforged:neoforge:26.1.2.41-beta"),
                "loader=neoforge + loader_version=latest resolves to the cached NeoForge value: "
                        + implementation);
    }

    @Test
    void latestSentinelAtUnknownMinecraftVersionFailsWithActionableMessage() throws IOException {
        // Unknown MC version + latest sentinel → resolver throws at the
        // point of use (depsOf forces afterEvaluate's dep declarations
        // to run), with the message naming the offending property +
        // directing the user to run allayResolveVersions.
        writeBuild("");
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=99.99
                loader_version=latest
                """);

        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments("dependencies", "--configuration", "implementation")
                .withProjectDir(projectDir)
                .buildAndFail();

        String out = result.getOutput();
        assertTrue(out.contains("loader_version=latest"),
                "error names the offending property: " + out);
        assertTrue(out.contains("99.99"),
                "error echoes the offending minecraft_version: " + out);
        assertTrue(out.contains("allayResolveVersions"),
                "error points the user to allayResolveVersions: " + out);
    }

    /**
     * Sibling of {@link #writeGradleProperties} that omits the default
     * {@code loader_version=0.16.0} line so callers can supply their own
     * (typically {@code loader_version=latest}) without ending up with
     * two declarations.
     */
    private void writeGradlePropertiesWithoutLoaderVersion(String extraProps) throws IOException {
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                """ + extraProps);
    }

    private String depsOf(String configuration) throws IOException {
        return run("dependencies", "--configuration", configuration).getOutput();
    }

    /**
     * Like {@link #depsOf} but pins the inner Gradle's user home to
     * {@link #seededGradleUserHome} so the plugin reads the cache seeded
     * by {@link #seedVersionCache}. The plain {@link #depsOf} helper does
     * NOT pass {@code --gradle-user-home}, which would point the resolver
     * at the user's real {@code ~/.gradle} (no seeded cache there) and the
     * latest-sentinel resolution would throw "run allayResolveVersions".
     */
    private String depsOfWithSeededHome(String configuration) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments("dependencies", "--configuration", configuration,
                        "--gradle-user-home=" + seededGradleUserHome.getAbsolutePath())
                .withProjectDir(projectDir)
                .build()
                .getOutput();
    }

    /**
     * Seed the per-user version cache that the redesigned AL-010 resolver
     * reads. Writes via the production {@link VersionDefaultsCache#write}
     * helper (rather than hand-rolling JSON) so the test can't drift from
     * the on-disk schema. The file lands at
     * {@code {seededGradleUserHome}/caches/allay/versions/{mc}.json} —
     * matching {@code AllayProperties.allayCacheRoot()} =
     * {@code {gradleUserHome}/caches/allay} — so the inner build, run with
     * {@code --gradle-user-home=seededGradleUserHome}, resolves against it.
     */
    private void seedVersionCache(String minecraftVersion,
                                  VersionDefaults.VersionPairing pairing) {
        java.nio.file.Path cacheRoot =
                seededGradleUserHome.toPath().resolve("caches/allay");
        java.nio.file.Path cachePath =
                VersionDefaultsCache.resolve(cacheRoot, minecraftVersion);
        VersionDefaultsCache.write(cachePath, minecraftVersion, pairing,
                java.time.Instant.now());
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
                "rootProject.name = \"allay-deps-test\"\n");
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
