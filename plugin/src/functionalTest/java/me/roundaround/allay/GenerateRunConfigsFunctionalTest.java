package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end coverage for the {@code generateRunConfigs} task wired in
 * {@code RunConfigConfigurator} (SPEC §5.16). Drives the task via
 * Gradle TestKit and inspects the emitted IDE files. The first test
 * downloads real Mojang artifacts (~100MB) into the static shared
 * {@link #gradleUserHome}; subsequent tests reuse the warm cache.
 */
class GenerateRunConfigsFunctionalTest {

    @TempDir
    File projectDir;

    // Static @TempDir = one dir shared across every test method in
    // the class. The first test pays the Mojang artifact download
    // (~100MB game JAR + assets); subsequent tests reuse the warm
    // cache and run in seconds.
    //
    // The inner Gradle build leaves locked cache files (file watcher
    // native libs, jar transforms) that JUnit's default cleanup can't
    // delete on Windows — a passing test would still fail at cleanup
    // time. CleanupMode.NEVER skips the delete; the OS clears Temp/
    // periodically so the cache leak is bounded.
    @TempDir(cleanup = CleanupMode.NEVER)
    static File gradleUserHome;

    @Test
    void emitsIntelliJXmlWhenIdeaDirPresent() throws IOException {
        new File(projectDir, ".idea").mkdirs();
        primeStubs("0.16.0", "fabric");

        BuildResult result = run("generateRunConfigs");
        assertTrue(result.getOutput().contains("BUILD SUCCESSFUL")
                || result.getOutput().toLowerCase().contains("build successful"),
                "build succeeds: " + result.getOutput());

        File clientXml = new File(projectDir, ".idea/runConfigurations/client.xml");
        File serverXml = new File(projectDir, ".idea/runConfigurations/server.xml");
        assertTrue(clientXml.exists(), "client.xml emitted: " + projectDir);
        assertTrue(serverXml.exists(), "server.xml emitted");

        String clientContents = Files.readString(clientXml.toPath(), StandardCharsets.UTF_8);
        assertTrue(clientContents.contains("MAIN_CLASS_NAME"));
        assertTrue(clientContents.contains("net.fabricmc.loader.impl.launch.knot.KnotClient"));
        assertTrue(clientContents.contains("allay:managed"),
                "managed marker comment included");
        assertTrue(clientContents.contains("<shortenClasspath name=\"ARGS_FILE\" />"));
    }

    @Test
    void emitsEclipseLaunchWhenProjectFilePresent() throws IOException {
        new File(projectDir, ".project").createNewFile();
        primeStubs("0.16.0", "fabric");

        run("generateRunConfigs");

        File serverLaunch = new File(projectDir, ".eclipse/launches/server.launch");
        assertTrue(serverLaunch.exists(),
                "server.launch emitted under .eclipse/launches/");
        String contents = Files.readString(serverLaunch.toPath(), StandardCharsets.UTF_8);
        assertTrue(contents.contains("org.eclipse.jdt.launching.localJavaApplication"));
        assertTrue(contents.contains("org.eclipse.buildship.core.classpathprovider"));
        assertTrue(contents.contains("KnotServer"));
    }

    @Test
    void emitsVscodeLaunchJsonWhenVscodeDirPresent() throws IOException {
        new File(projectDir, ".vscode").mkdirs();
        primeStubs("0.16.0", "fabric");

        run("generateRunConfigs");

        File launchJson = new File(projectDir, ".vscode/launch.json");
        assertTrue(launchJson.exists(), "launch.json emitted");
        String contents = Files.readString(launchJson.toPath(), StandardCharsets.UTF_8);
        assertTrue(contents.contains("\"version\": \"0.2.0\""), "skeleton: " + contents);
        assertTrue(contents.contains("\"name\": \"client\""), "client entry: " + contents);
        assertTrue(contents.contains("\"name\": \"server\""), "server entry: " + contents);
        assertTrue(contents.contains("\"_allay\": \"managed\""), "managed marker present");
        assertTrue(contents.contains("KnotClient"));
    }

    @Test
    void emitsNothingWhenNoIdeMarkerPresent() throws IOException {
        // No .idea/, no .project, no .vscode/.
        primeStubs("0.16.0", "fabric");

        BuildResult result = run("generateRunConfigs");
        assertTrue(result.getOutput().contains("no IDE marker found"),
                "lifecycle log warns about missing IDE markers: " + result.getOutput());
        assertFalse(new File(projectDir, ".idea").exists());
    }

    @Test
    void emitsAuthenticatedSpecAsGradleRunConfiguration() throws IOException {
        // runClientAuthenticated emits as an IntelliJ
        // GradleRunConfiguration (not Application) so the IDE invokes
        // `./gradlew :runClientAuthenticated` — the token refresh runs
        // at task time rather than at IDE launch time.
        new File(projectDir, ".idea").mkdirs();
        primeStubs("0.16.0", "fabric");

        run("generateRunConfigs");

        File runConfigsDir = new File(projectDir, ".idea/runConfigurations");
        assertTrue(new File(runConfigsDir, "client.xml").exists(),
                "canonical client.xml emitted");
        assertTrue(new File(runConfigsDir, "server.xml").exists(),
                "canonical server.xml emitted");
        assertFalse(new File(runConfigsDir, "clientWithDevLogin.xml").exists(),
                "DevLogin sibling retired in favor of :runClientAuthenticated (AL-032)");

        // The authenticated sibling is sanitized "client (authenticated)"
        // → "client__authenticated_".xml (sanitizeFileName replaces
        // every non-[a-zA-Z0-9$_-] char with _).
        File authXml = new File(runConfigsDir, "client__authenticated_.xml");
        assertTrue(authXml.exists(),
                "authenticated sibling emitted under .idea/runConfigurations/: "
                        + runConfigsDir);
        String contents = Files.readString(authXml.toPath(), StandardCharsets.UTF_8);
        assertTrue(contents.contains("type=\"GradleRunConfiguration\""),
                "auth sibling is a GradleRunConfiguration, not Application: " + contents);
        assertTrue(contents.contains(":runClientAuthenticated"),
                "wraps the :runClientAuthenticated Gradle task: " + contents);
    }

    @Test
    void emitsAuthenticatedSpecAsEclipseBuildshipLaunch() throws IOException {
        new File(projectDir, ".project").createNewFile();
        primeStubs("0.16.0", "fabric");

        run("generateRunConfigs");

        File launchesDir = new File(projectDir, ".eclipse/launches");
        File authLaunch = new File(launchesDir, "client__authenticated_.launch");
        assertTrue(authLaunch.exists(),
                "authenticated sibling emitted as .eclipse/launches/*.launch: " + launchesDir);
        String contents = Files.readString(authLaunch.toPath(), StandardCharsets.UTF_8);
        assertTrue(contents.contains("org.eclipse.buildship.core.launch.runconfiguration"),
                "Buildship launch type: " + contents);
        assertTrue(contents.contains("value=\":runClientAuthenticated\""),
                "wraps the :runClientAuthenticated Gradle task: " + contents);
    }

    @Test
    void vscodeLaunchJsonSkipsAuthenticatedSpec() throws IOException {
        new File(projectDir, ".vscode").mkdirs();
        primeStubs("0.16.0", "fabric");

        run("generateRunConfigs");

        File launchJson = new File(projectDir, ".vscode/launch.json");
        assertTrue(launchJson.exists());
        String contents = Files.readString(launchJson.toPath(), StandardCharsets.UTF_8);
        // The Application-style entries land.
        assertTrue(contents.contains("\"name\": \"client\""), "client entry: " + contents);
        assertTrue(contents.contains("\"name\": \"server\""), "server entry: " + contents);
        // The authenticated entry is intentionally skipped — VS Code
        // doesn't have a first-class Gradle launch type in launch.json.
        assertFalse(contents.contains("authenticated"),
                "no authenticated entry in launch.json (vscode-gradle handles invocation): "
                        + contents);
    }

    @Test
    void emitsNoModSpecsAsGradleRunConfigurationsInIdeaAndEclipse() throws IOException {
        // AL-013: runClient[Server]NoMod must launch with the consumer's
        // mod NOT on the classpath. The JavaExec side already omits the
        // source-set output, but an Application-style IDE config would
        // have the IDE rebuild classpath from the module's mainSourceSet
        // at IDE-launch time and pull the mod back in. The fix: emit
        // them as GRADLE_TASK so the IDE invokes the Gradle task
        // (already correct) rather than building its own JVM launch.
        new File(projectDir, ".idea").mkdirs();
        new File(projectDir, ".project").createNewFile();
        primeStubs("0.16.0", "fabric");

        run("generateRunConfigs");

        // IntelliJ: sanitized "client (no mod)" → "client__no_mod_.xml"
        File ideaNoModClient = new File(projectDir,
                ".idea/runConfigurations/client__no_mod_.xml");
        File ideaNoModServer = new File(projectDir,
                ".idea/runConfigurations/server__no_mod_.xml");
        assertTrue(ideaNoModClient.exists(),
                "no-mod client config emitted under .idea/runConfigurations/: "
                        + ideaNoModClient);
        assertTrue(ideaNoModServer.exists(),
                "no-mod server config emitted under .idea/runConfigurations/: "
                        + ideaNoModServer);
        String ideaClient = Files.readString(ideaNoModClient.toPath(), StandardCharsets.UTF_8);
        assertTrue(ideaClient.contains("type=\"GradleRunConfiguration\""),
                "no-mod IDEA config is a GradleRunConfiguration, not Application: "
                        + ideaClient);
        assertTrue(ideaClient.contains(":runClientNoMod"),
                "wraps the :runClientNoMod Gradle task: " + ideaClient);

        // Eclipse: sanitized "client (no mod)" → "client__no_mod_.launch"
        File eclipseNoModClient = new File(projectDir,
                ".eclipse/launches/client__no_mod_.launch");
        assertTrue(eclipseNoModClient.exists(),
                "no-mod client emitted as .eclipse/launches/*.launch: "
                        + eclipseNoModClient);
        String eclipseClient = Files.readString(eclipseNoModClient.toPath(),
                StandardCharsets.UTF_8);
        assertTrue(eclipseClient.contains(
                        "org.eclipse.buildship.core.launch.runconfiguration"),
                "no-mod Eclipse config is a Buildship launch: " + eclipseClient);
        assertTrue(eclipseClient.contains("value=\":runClientNoMod\""),
                "wraps the :runClientNoMod Gradle task: " + eclipseClient);
    }

    @Test
    void vscodeLaunchJsonSkipsNoModSpecs() throws IOException {
        // Same VS Code policy as runClientAuthenticated: GRADLE_TASK
        // specs are skipped in launch.json because vscode-gradle owns
        // Gradle-task invocation through its task picker, and
        // launch.json has no first-class "invoke this Gradle task" form.
        new File(projectDir, ".vscode").mkdirs();
        primeStubs("0.16.0", "fabric");

        run("generateRunConfigs");

        File launchJson = new File(projectDir, ".vscode/launch.json");
        assertTrue(launchJson.exists());
        String contents = Files.readString(launchJson.toPath(), StandardCharsets.UTF_8);
        assertFalse(contents.contains("no mod"),
                "no-mod entries skipped in VS Code launch.json (vscode-gradle handles invocation): "
                        + contents);
        assertFalse(contents.contains("runClientNoMod"),
                "no-mod entries skipped in VS Code launch.json: " + contents);
    }

    @Test
    void rerunRefreshesMarkedConfigsAndPreservesUnmarkedOnes() throws IOException {
        new File(projectDir, ".idea").mkdirs();
        primeStubs("0.16.0", "fabric");

        run("generateRunConfigs");
        File clientXml = new File(projectDir, ".idea/runConfigurations/client.xml");
        assertTrue(clientXml.exists());

        // Simulate a user taking ownership: drop the marker, edit content.
        String userOwned = "<component>\n  <hand-edited/>\n</component>\n";
        Files.writeString(clientXml.toPath(), userOwned, StandardCharsets.UTF_8);

        // --rerun-tasks bypasses Gradle's UP-TO-DATE check so the writer
        // re-evaluates the file's marker and the merge policy is exercised
        // in the test even when no input changed.
        run("generateRunConfigs", "--rerun-tasks");

        // Marker absent → file untouched.
        assertTrue(Files.readString(clientXml.toPath(), StandardCharsets.UTF_8)
                        .contains("<hand-edited/>"),
                "user-owned config without marker is preserved on re-run");
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(allArgs(args))
                .withProjectDir(projectDir)
                .build();
    }

    private String[] allArgs(String[] base) {
        // --gradle-user-home pins the inner Gradle's caches dir to the
        // shared static @TempDir, so all tests reuse the same warm
        // Mojang artifact cache (first test pays the download, rest
        // reuse). It also keeps the inner build's caches isolated from
        // the user's real ~/.gradle so the test stays hermetic.
        String[] all = new String[base.length + 1];
        System.arraycopy(base, 0, all, 0, base.length);
        all[base.length] = "--gradle-user-home=" + gradleUserHome.getAbsolutePath();
        return all;
    }

    private void primeStubs(String loaderVersion, String loader) throws IOException {
        primeStubs(loaderVersion, loader, "");
    }

    /**
     * Lay down the consumer-side build script + gradle.properties for
     * one test. The task chain {@code generateRunConfigs} depends on
     * (fetchVersionMetadata, fetchAssets, extractNatives) downloads
     * real Mojang artifacts on first invocation; the static shared
     * {@link #gradleUserHome} caches them so subsequent tests reuse
     * the warm cache.
     */
    private void primeStubs(String loaderVersion, String loader, String extraProps) throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-genrunconfigs-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=%s
                loader=%s
                %s""".formatted(loaderVersion, loader, extraProps));
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
