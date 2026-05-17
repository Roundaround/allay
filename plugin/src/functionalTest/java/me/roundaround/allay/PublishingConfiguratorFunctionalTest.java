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
 * SPEC §5.8 — Maven publishing wiring. The actual publish workflow is
 * Gradle's, so we test the wiring contract: the publication is registered
 * with the right coordinates, the remote repo is registered with
 * password creds, the convenience aliases exist, and the
 * openMavenLocalRepo task is always present (independent of creds).
 *
 * <p>An end-to-end {@code publishToMavenLocal} smoke is left out of CI
 * because it would tie the test to the network-bound game-artifact
 * chain (see ResourcesConfiguratorFunctionalTest comments for the same
 * tradeoff); maven-publish itself is well-tested upstream.
 */
class PublishingConfiguratorFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void openMavenLocalRepoTaskAlwaysRegistered() throws IOException {
        writeBuild("");
        writeGradleProperties("");

        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("openMavenLocalRepo"),
                "openMavenLocalRepo task registered without creds (developer convenience): " + out);
    }

    @Test
    void publishingTasksAbsentWithoutCredentials() throws IOException {
        writeBuild("");
        writeGradleProperties("");

        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertFalse(out.contains("publishLocal "),
                "publishLocal NOT registered without creds (no publication exists): " + out);
        assertFalse(out.contains("publishRelease "),
                "publishRelease NOT registered without creds: " + out);
    }

    @Test
    void publishLocalRegisteredWithCredentialsButPublishReleaseRequiresSelfHostedUrl() throws IOException {
        writeBuild("");
        writeGradleProperties("""
                selfHostedMavenUser=testuser
                selfHostedMavenPass=testpass
                """);

        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("publishLocal"),
                "publishLocal registered when creds are set (mavenLocal is always available): " + out);
        assertFalse(out.contains("publishRelease "),
                "publishRelease NOT registered without selfHostedMavenUrl — the plugin "
                        + "no longer ships with a single-tenant default URL (AL-006): " + out);
        assertTrue(out.contains("openMavenLocalRepo"),
                "openMavenLocalRepo still registered: " + out);
    }

    @Test
    void publishReleaseRegisteredWhenSelfHostedMavenConfigured() throws IOException {
        writeBuild("");
        writeGradleProperties("""
                selfHostedMavenUser=testuser
                selfHostedMavenPass=testpass
                selfHostedMavenUrl=https://example.invalid/releases/
                """);

        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("publishLocal"),
                "publishLocal registered: " + out);
        assertTrue(out.contains("publishRelease"),
                "publishRelease registered when URL is set: " + out);
    }

    @Test
    void publicationCoordinatesMatchSpec() throws IOException {
        writeBuild("""
                tasks.register("printPub") {
                    val pub = publishing.publications.named<org.gradle.api.publish.maven.MavenPublication>("maven")
                    doLast {
                        val p = pub.get()
                        println("GROUP: " + p.groupId)
                        println("ARTIFACT: " + p.artifactId)
                        println("VERSION: " + p.version)
                    }
                }
                """);
        writeGradleProperties("""
                selfHostedMavenUser=testuser
                selfHostedMavenPass=testpass
                """);

        String out = run("printPub").getOutput();
        assertTrue(out.contains("GROUP: com.example"),
                "groupId == group_id property: " + out);
        assertTrue(out.contains("ARTIFACT: testmod"),
                "artifactId == mod_id property: " + out);
        assertTrue(out.contains("VERSION: 0.1.0+26.1"),
                "version == {modVersion}+{minecraftVersion}: " + out);
    }

    @Test
    void remoteRepoRegisteredWithSelfHostedUrlAndPasswordCreds() throws IOException {
        writeBuild("""
                tasks.register("printRepos") {
                    val repoNames = publishing.repositories.map { repo ->
                        if (repo is org.gradle.api.artifacts.repositories.MavenArtifactRepository) {
                            "${repo.name}@${repo.url}"
                        } else {
                            repo.name
                        }
                    }
                    doLast {
                        repoNames.forEach { println("REPO: " + it) }
                    }
                }
                """);
        writeGradleProperties("""
                selfHostedMavenUser=testuser
                selfHostedMavenPass=testpass
                selfHostedMavenName=MyCompanyMaven
                selfHostedMavenUrl=https://maven.example.invalid/releases/
                """);

        String out = run("printRepos").getOutput();
        assertTrue(out.contains("MyCompanyMaven"),
                "Remote repo registered with the configured selfHostedMavenName: " + out);
        assertTrue(out.contains("https://maven.example.invalid/releases/"),
                "Remote URL points at the configured selfHostedMavenUrl: " + out);
    }

    @Test
    void remoteRepoAbsentWhenSelfHostedUrlUnset() throws IOException {
        writeBuild("""
                tasks.register("printRepos") {
                    val repoNames = publishing.repositories.map { it.name }
                    doLast {
                        if (repoNames.isEmpty()) {
                            println("REPOS: (none)")
                        } else {
                            repoNames.forEach { println("REPO: " + it) }
                        }
                    }
                }
                """);
        writeGradleProperties("""
                selfHostedMavenUser=testuser
                selfHostedMavenPass=testpass
                """);

        String out = run("printRepos").getOutput();
        assertTrue(out.contains("REPOS: (none)"),
                "No remote repo registered without selfHostedMavenUrl (AL-006): " + out);
    }

    @Test
    void selfHostedMavenNameDefaultsWhenOnlyUrlSet() throws IOException {
        writeBuild("""
                tasks.register("printRepos") {
                    val repoNames = publishing.repositories.map { it.name }
                    doLast {
                        repoNames.forEach { println("REPO: " + it) }
                    }
                }
                """);
        writeGradleProperties("""
                selfHostedMavenUser=testuser
                selfHostedMavenPass=testpass
                selfHostedMavenUrl=https://maven.example.invalid/releases/
                """);

        String out = run("printRepos").getOutput();
        assertTrue(out.contains("REPO: SelfHostedMaven"),
                "selfHostedMavenName falls back to the SelfHostedMaven default: " + out);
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
                "rootProject.name = \"allay-publishing-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                """ + extraScript);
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
