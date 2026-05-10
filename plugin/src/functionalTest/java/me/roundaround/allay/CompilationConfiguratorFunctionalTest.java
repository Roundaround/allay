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
 * Verifies the SPEC §5.3 (dependencies) and §5.2 (repositories) contracts
 * end-to-end. Each test sets up a consumer with a specific property
 * combination and inspects what Gradle reports — either via the standard
 * {@code dependencies} task (for declared coordinates) or via a tiny
 * inline {@code printRepos}/{@code printConfigs} task (for state that
 * {@code dependencies} doesn't expose).
 *
 * <p>Tests run with the plugin classpath injected by TestKit. The plugin
 * api jar dep declared at {@code me.roundaround:allay:<v>:api} resolves
 * from the user's real Maven Local because Phase 0's smoke test
 * publishes there; if a future change breaks publish-to-local, the
 * tests here will fail with an unresolved-dep marker.
 */
class CompilationConfiguratorFunctionalTest {
    @TempDir
    File projectDir;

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
                dev_login_version=1.0.0
                init_loader_testing=true
                """);

        String implementation = depsOf("implementation");
        String testImplementation = depsOf("testImplementation");

        assertTrue(implementation.contains("net.fabricmc.fabric-api:fabric-api:0.100.0+26.1"),
                "fabric-api gets +mc-version appended when fabric_version doesn't already contain +: " + implementation);
        assertTrue(implementation.contains("com.terraformersmc:modmenu:11.0.0"));
        assertTrue(implementation.contains("com.ptsmods:devlogin:1.0.0"));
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
    void quiltLoaderTestingPiggybacksOnFabricHarness() throws IOException {
        writeBuild("");
        writeGradleProperties("""
                loader=quilt
                loader_version=0.20.0
                init_loader_testing=true
                """);

        String testImplementation = depsOf("testImplementation");
        // Quilt loader is binary-compatible with Fabric, so the Fabric harness works.
        assertTrue(testImplementation.contains("net.fabricmc:fabric-loader-junit:0.20.0"),
                "Quilt consumers piggyback on the Fabric harness: " + testImplementation);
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
                dev_login_version=1.0.0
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
        assertFalse(implementation.contains("com.ptsmods:devlogin"),
                "devlogin ignored when loader=neoforge: " + implementation);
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
    void forgeLoaderSwapsLauncherToMinecraftforgeWithMcPrefix() throws IOException {
        writeBuild("");
        writeGradleProperties("loader=forge\n");

        String implementation = depsOf("implementation");
        // Forge's published coord uses {mc}-{forge} (LoaderProfile.FORGE
        // sets prefixVersionWithMinecraftVersion = true), so loader_version
        // = 0.16.0 + minecraft_version = 26.1 → 26.1-0.16.0.
        assertTrue(implementation.contains("net.minecraftforge:forge:26.1-0.16.0"),
                "loader=forge swaps launcher to net.minecraftforge:forge with MC prefix: " + implementation);
    }

    @Test
    void quiltLoaderSwapsLauncherButKeepsFabricAddons() throws IOException {
        writeBuild("");
        writeGradleProperties("""
                loader=quilt
                fabric_version=0.100.0
                mod_menu_version=11.0.0
                """);

        String implementation = depsOf("implementation");
        assertTrue(implementation.contains("org.quiltmc:quilt-loader:0.16.0"),
                "loader=quilt swaps launcher to org.quiltmc:quilt-loader: " + implementation);
        assertTrue(implementation.contains("net.fabricmc.fabric-api:fabric-api"),
                "Quilt is Fabric-compatible — fabric-api still gets added: " + implementation);
        assertTrue(implementation.contains("com.terraformersmc:modmenu:11.0.0"),
                "Quilt is Fabric-compatible — modmenu still gets added: " + implementation);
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
        for (String valid : new String[]{"fabric", "neoforge", "forge", "quilt"}) {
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
    void roundaroundRepoAlwaysRegistered_loaderRepoSwapsPerLoader() throws IOException {
        writeBuild("""
                tasks.register("printRepos") {
                    val names = repositories.map { it.name }
                    doLast { names.forEach { println("REPO: " + it) } }
                }
                """);
        writeGradleProperties("");

        String repos = run("printRepos").getOutput();
        assertTrue(repos.contains("REPO: RoundaroundMaven"), "Roundaround repo always present: " + repos);
        assertTrue(repos.contains("REPO: FabricMC"),
                "FabricMC repo present when loader=fabric (default): " + repos);
        assertTrue(repos.contains("REPO: MojangLibraries"),
                "Mojang library Maven (libraries.minecraft.net) is registered loader-agnostic: " + repos);
        assertFalse(repos.contains("REPO: ModMenu"), "ModMenu repo absent when mod_menu_version unset: " + repos);

        // Switch to neoforge — repo dispatch swaps.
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

    private String depsOf(String configuration) throws IOException {
        return run("dependencies", "--configuration", configuration).getOutput();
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
