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
 * password creds, the convenience aliases exist, the openMavenLocalRepo
 * task is always present (independent of creds), and per-variant
 * artifacts get attached when variants are declared.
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
    void publishingTasksRegisteredWithCredentials() throws IOException {
        writeBuild("");
        writeGradleProperties("""
                selfHostedMavenUser=testuser
                selfHostedMavenPass=testpass
                """);

        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("publishLocal"),
                "publishLocal registered when creds are set: " + out);
        assertTrue(out.contains("publishRelease"),
                "publishRelease registered when creds are set: " + out);
        assertTrue(out.contains("openMavenLocalRepo"),
                "openMavenLocalRepo still registered: " + out);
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
    void remoteRepoRegisteredWithRoundaroundUrlAndPasswordCreds() throws IOException {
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
                """);

        String out = run("printRepos").getOutput();
        assertTrue(out.contains("RoundaroundMaven"),
                "Remote repo registered with name RoundaroundMaven: " + out);
        assertTrue(out.contains("https://maven.rnda.dev/releases/"),
                "Remote URL points at the Roundaround Maven: " + out);
    }

    @Test
    void variantArtifactsAttachedWithCorrectClassifiers() throws IOException {
        // When variants are declared, the publication should carry one
        // additional binary + sources artifact per non-BASE variant with the
        // variant name as the classifier.
        writeBuild("""
                allay {
                    variants {
                        create("ALPHA", "BETA")
                    }
                }
                tasks.register("printArtifacts") {
                    val pub = publishing.publications.named<org.gradle.api.publish.maven.MavenPublication>("maven")
                    doLast {
                        val artifacts = pub.get().artifacts
                        artifacts.forEach { a ->
                            println("ARTIFACT: " + a.file.name + " classifier=" + a.classifier)
                        }
                    }
                }
                """);
        writeGradleProperties("""
                selfHostedMavenUser=testuser
                selfHostedMavenPass=testpass
                """);

        String out = run("printArtifacts").getOutput();
        // Two variants × 2 (binary + sources) = 4 extra artifacts. Plus
        // whatever the java component contributes (jar + sources).
        assertTrue(out.contains("classifier=ALPHA"),
                "ALPHA binary artifact attached with variant classifier: " + out);
        assertTrue(out.contains("classifier=ALPHA-sources"),
                "ALPHA sources artifact attached with -sources suffix: " + out);
        assertTrue(out.contains("classifier=BETA"),
                "BETA binary artifact attached: " + out);
        assertTrue(out.contains("classifier=BETA-sources"),
                "BETA sources artifact attached: " + out);
    }

    @Test
    void noVariantsDeclaredMeansNoExtraArtifacts() throws IOException {
        writeBuild("""
                tasks.register("printArtifacts") {
                    val pub = publishing.publications.named<org.gradle.api.publish.maven.MavenPublication>("maven")
                    doLast {
                        val artifacts = pub.get().artifacts
                        artifacts.forEach { a ->
                            println("ARTIFACT: " + a.file.name + " classifier=" + (a.classifier ?: "<empty>"))
                        }
                    }
                }
                """);
        writeGradleProperties("""
                selfHostedMavenUser=testuser
                selfHostedMavenPass=testpass
                """);

        String out = run("printArtifacts").getOutput();
        // BASE-only consumer: no variant classifiers should appear.
        assertFalse(out.contains("classifier=ALPHA"));
        assertFalse(out.contains("classifier=BETA"));
    }

    @Test
    void generateModuleMetadataDependsOnVariantJarsWhenVariantsDeclared() throws IOException {
        writeBuild("""
                allay {
                    variants {
                        create("ALPHA")
                    }
                }
                tasks.register("printGmm") {
                    val gmm = tasks.named("generateMetadataFileForMavenPublication")
                    val deps = gmm.get().taskDependencies.getDependencies(gmm.get()).map { it.name }.sorted()
                    doLast { println("GMM_DEPS: " + deps) }
                }
                """);
        writeGradleProperties("""
                selfHostedMavenUser=testuser
                selfHostedMavenPass=testpass
                """);

        String out = run("printGmm").getOutput();
        assertTrue(out.contains("variantJars"),
                "GenerateModuleMetadata depends on variantJars so the .module file "
                        + "lists variant artifacts: " + out);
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
