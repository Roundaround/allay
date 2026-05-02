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
    void roundaroundRepoAlwaysRegistered_modMenuRepoOnlyWhenRequested() throws IOException {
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
                "FabricMC repo always present (fabric-loader is unconditional): " + repos);
        assertFalse(repos.contains("REPO: ModMenu"), "ModMenu repo absent when mod_menu_version unset: " + repos);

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
