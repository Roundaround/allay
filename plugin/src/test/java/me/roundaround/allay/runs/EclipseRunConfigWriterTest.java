package me.roundaround.allay.runs;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EclipseRunConfigWriterTest {

    @TempDir Path tmp;

    private static RunConfigSpec serverSpec() {
        return new RunConfigSpec(
                "runServer", "server", "Launch server.",
                RunConfigSpec.Kind.SERVER,
                "net.fabricmc.loader.impl.launch.knot.KnotServer",
                new File("/some/run"),
                List.of("-Xmx2G"),
                List.of(),
                Map.of(),
                Map.of(),
                List.of("--nogui"),
                "runtimeClasspath",
                "test-mod.main",
                "test-mod");
    }

    private static IdeRunConfigWriter.ResolvedTokens noguiTokens() {
        return new IdeRunConfigWriter.ResolvedTokens(
                List.of("--nogui"), List.of(), Map.of());
    }

    @Test
    void renderEmitsLaunchConfigurationWithBuildshipClasspathProvider() {
        String xml = EclipseRunConfigWriter.render(serverSpec(), noguiTokens());

        assertTrue(xml.contains("<?xml version=\"1.0\""), "xml decl present");
        assertTrue(xml.contains("type=\"org.eclipse.jdt.launching.localJavaApplication\""));
        assertTrue(xml.contains("<!-- " + IdeRunConfigWriter.MARKER + " -->"));
        assertTrue(xml.contains("CLASSPATH_PROVIDER\" value=\"org.eclipse.buildship.core.classpathprovider\""),
                "Buildship classpath provider wired: " + xml);
        assertTrue(xml.contains("MAIN_TYPE\" value=\"net.fabricmc.loader.impl.launch.knot.KnotServer\""));
        assertTrue(xml.contains("PROGRAM_ARGUMENTS\" value=\"--nogui\""));
        assertTrue(xml.contains("PROJECT_ATTR\" value=\"test-mod\""));
        assertTrue(xml.contains("WORKING_DIRECTORY\" value=\"${workspace_loc:test-mod}/run\""));
        assertTrue(xml.contains("ATTR_ATTR_USE_ARGFILE\" value=\"true\""));
        assertFalse(xml.contains("ATTR_USE_START_ON_FIRST_THREAD"),
                "server doesn't set the macOS LWJGL flag");
    }

    @Test
    void clientSetsStartOnFirstThread() {
        RunConfigSpec clientSpec = new RunConfigSpec(
                "runClient", "client", "desc", RunConfigSpec.Kind.CLIENT,
                "Main", new File("run"), List.of("-Xmx2G"), List.of(),
                Map.of(), Map.of(), List.of(), "runtimeClasspath",
                "test.main", "test");
        String xml = EclipseRunConfigWriter.render(clientSpec,
                new IdeRunConfigWriter.ResolvedTokens(List.of(), List.of(), Map.of()));
        assertTrue(xml.contains("ATTR_USE_START_ON_FIRST_THREAD\" value=\"true\""),
                "client sets macOS LWJGL flag: " + xml);
    }

    @Test
    void renderRoundtripsEnvVars() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("MOD_CLASSES", "/foo/bar");
        IdeRunConfigWriter.ResolvedTokens tokens = new IdeRunConfigWriter.ResolvedTokens(
                List.of(), List.of(), env);

        String xml = EclipseRunConfigWriter.render(serverSpec(), tokens);
        assertTrue(xml.contains("<mapEntry key=\"MOD_CLASSES\" value=\"/foo/bar\"/>"));
    }

    @Test
    void writeRespectsMarker() throws IOException {
        File rootDir = tmp.toFile();
        File projDir = new File(rootDir, "subproject");
        projDir.mkdirs();
        new File(projDir, ".project").createNewFile();

        EclipseRunConfigWriter writer = new EclipseRunConfigWriter();

        // First write — file does not exist.
        writer.write(rootDir, projDir, serverSpec(), noguiTokens());
        Path expected = projDir.toPath().resolve(".eclipse/launches/server.launch");
        assertTrue(Files.exists(expected));
        String first = Files.readString(expected, StandardCharsets.UTF_8);
        assertTrue(first.contains(IdeRunConfigWriter.MARKER));

        // Second write — marker present, regenerates.
        Files.writeString(expected, first.replace("--nogui", "--stale-edit"));
        writer.write(rootDir, projDir, serverSpec(), noguiTokens());
        String second = Files.readString(expected, StandardCharsets.UTF_8);
        assertTrue(second.contains("--nogui"), "regenerated when marker present");
        assertFalse(second.contains("--stale-edit"));

        // Third write — user removes the marker, takes ownership.
        String userOwned = second.replace("<!-- " + IdeRunConfigWriter.MARKER + " -->",
                "<!-- user-managed -->");
        Files.writeString(expected, userOwned);
        writer.write(rootDir, projDir, serverSpec(), noguiTokens());
        assertEquals(userOwned, Files.readString(expected, StandardCharsets.UTF_8),
                "no marker → leave alone");
    }

    @Test
    void renderGradleTaskEmitsBuildshipLaunchConfig() {
        RunConfigSpec gradleSpec = new RunConfigSpec(
                "runClientAuthenticated",
                "client (authenticated)",
                "Launches the client using the cached Microsoft account.",
                RunConfigSpec.Kind.CLIENT,
                "ignored.MainClass",
                new File("run"),
                List.of(), List.of(), Map.of(), Map.of(), List.of(),
                "runtimeClasspath", "ignored", "test-mod",
                RunConfigSpec.LaunchStyle.GRADLE_TASK);

        String xml = EclipseRunConfigWriter.render(gradleSpec,
                new IdeRunConfigWriter.ResolvedTokens(List.of(), List.of(), Map.of()));

        assertTrue(xml.contains("type=\"org.eclipse.buildship.core.launch.runconfiguration\""),
                "Buildship launch type, not localJavaApplication: " + xml);
        assertTrue(xml.contains("key=\"tasks\" value=\":runClientAuthenticated\""),
                "task name set: " + xml);
        assertTrue(xml.contains("${workspace_loc:test-mod}"),
                "working dir resolves at workspace-loc: " + xml);
        assertTrue(xml.contains("<!-- " + IdeRunConfigWriter.MARKER + " -->"),
                "managed marker present: " + xml);
        // Application-style fields are NOT emitted in Gradle mode.
        assertFalse(xml.contains("MAIN_TYPE"),
                "Gradle mode skips MAIN_TYPE — Buildship + Gradle task own it: " + xml);
        assertFalse(xml.contains("CLASSPATH_PROVIDER"),
                "Gradle mode skips classpath provider: " + xml);
    }

    @Test
    void renderGradleTaskQualifiesTaskPathForSubproject() {
        // AL-013 multi-subproject: gradleProjectPath = ":fabric" → the
        // Buildship launch must invoke ":fabric:runClientNoMod" so the
        // task resolves correctly in multi-subproject layouts.
        RunConfigSpec subprojectSpec = new RunConfigSpec(
                "runClientNoMod",
                "client (no mod)",
                "Launches the client WITHOUT the consumer's mod loaded.",
                RunConfigSpec.Kind.CLIENT,
                "ignored.MainClass",
                new File("run"),
                List.of(), List.of(), Map.of(), Map.of(), List.of(),
                "runtimeClasspath", "examplemod.fabric.main", "fabric",
                RunConfigSpec.LaunchStyle.GRADLE_TASK,
                ":fabric");

        String xml = EclipseRunConfigWriter.render(subprojectSpec,
                new IdeRunConfigWriter.ResolvedTokens(List.of(), List.of(), Map.of()));

        assertTrue(xml.contains("key=\"tasks\" value=\":fabric:runClientNoMod\""),
                "qualified task path emitted for subprojects: " + xml);
        assertFalse(xml.contains("key=\"tasks\" value=\":runClientNoMod\""),
                "bare :taskName MUST NOT appear in subproject specs (won't resolve): " + xml);
    }

    @Test
    void isApplicableRequiresProjectFile() {
        File rootDir = tmp.toFile();
        File projDir = new File(rootDir, "p");
        projDir.mkdirs();
        EclipseRunConfigWriter writer = new EclipseRunConfigWriter();

        assertFalse(writer.isApplicable(rootDir, projDir),
                "no .project → not applicable");

        try {
            new File(projDir, ".project").createNewFile();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        assertTrue(writer.isApplicable(rootDir, projDir));
    }
}
