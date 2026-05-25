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

/**
 * Unit tests for {@link IntelliJRunConfigWriter}'s rendering + marker
 * merge policy. Doesn't go through Gradle — calls {@code render(...)}
 * directly to assert the XML payload, and exercises the file-write
 * path against {@link TempDir}.
 */
class IntelliJRunConfigWriterTest {

    @TempDir Path tmp;

    private static RunConfigSpec sampleSpec() {
        return new RunConfigSpec(
                "runClient",
                "client",
                "Launches the Minecraft client (fabric loader).",
                RunConfigSpec.Kind.CLIENT,
                "net.fabricmc.loader.impl.launch.knot.KnotClient",
                new File("/some/run"),
                List.of("-Xmx2G", "-Dfabric.development=true"),
                List.of(),
                Map.of(),
                Map.of(),
                List.of("--gameDir", "/some/run", "--username", "Player"),
                "runtimeClasspath",
                "test-mod.main",
                "test-mod");
    }

    private static IdeRunConfigWriter.ResolvedTokens emptyTokens() {
        return new IdeRunConfigWriter.ResolvedTokens(
                List.of("--gameDir", "/some/run", "--username", "Player"),
                List.of(),
                Map.of());
    }

    @Test
    void renderEmitsMainClassModuleArgsAndMarker() {
        String xml = IntelliJRunConfigWriter.render(sampleSpec(), emptyTokens());

        assertTrue(xml.contains("<!-- " + IdeRunConfigWriter.MARKER + " -->"),
                "marker comment present: " + xml);
        assertTrue(xml.contains("MAIN_CLASS_NAME\" value=\"net.fabricmc.loader.impl.launch.knot.KnotClient\""),
                "main class wired: " + xml);
        assertTrue(xml.contains("<module name=\"test-mod.main\" />"),
                "module reference: " + xml);
        assertTrue(xml.contains("PROGRAM_PARAMETERS\" value=\"--gameDir /some/run --username Player\""),
                "program args joined: " + xml);
        assertTrue(xml.contains("VM_PARAMETERS\" value=\"-Xmx2G -Dfabric.development=true\""),
                "vm args joined: " + xml);
        assertTrue(xml.contains("<shortenClasspath name=\"ARGS_FILE\" />"),
                "shortenClasspath hint present: " + xml);
        assertTrue(xml.contains("WORKING_DIRECTORY\" value=\"$PROJECT_DIR$/run\""),
                "working dir relative to PROJECT_DIR: " + xml);
    }

    @Test
    void renderRoundtripsEnvVars() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("MOD_CLASSES", "/a:/b");
        env.put("FOO", "bar");
        IdeRunConfigWriter.ResolvedTokens tokens = new IdeRunConfigWriter.ResolvedTokens(
                List.of(), List.of(), env);

        String xml = IntelliJRunConfigWriter.render(sampleSpec(), tokens);
        assertTrue(xml.contains("<env name=\"MOD_CLASSES\" value=\"/a:/b\" />"));
        assertTrue(xml.contains("<env name=\"FOO\" value=\"bar\" />"));
    }

    @Test
    void renderEscapesXmlSpecialChars() {
        RunConfigSpec spec = new RunConfigSpec(
                "runClient", "Quoted & Special <Name>", "desc",
                RunConfigSpec.Kind.CLIENT, "Main", new File("run"),
                List.of("-Da=\"q\""), List.of(), Map.of(), Map.of(),
                List.of("--name", "<x>"), "runtimeClasspath", "module", "project");
        IdeRunConfigWriter.ResolvedTokens tokens = new IdeRunConfigWriter.ResolvedTokens(
                List.of("--name", "<x>"), List.of(), Map.of());

        String xml = IntelliJRunConfigWriter.render(spec, tokens);
        assertTrue(xml.contains("name=\"Quoted &amp; Special &lt;Name&gt;\""));
        assertTrue(xml.contains("--name &lt;x&gt;"));
        assertTrue(xml.contains("-Da=&quot;q&quot;"));
    }

    @Test
    void writeCreatesFileWhenAbsent() throws IOException {
        File rootDir = tmp.toFile();
        new File(rootDir, ".idea").mkdirs();

        IntelliJRunConfigWriter writer = new IntelliJRunConfigWriter();
        RunConfigSpec spec = sampleSpec();
        writer.write(rootDir, rootDir, spec, emptyTokens());

        Path expected = rootDir.toPath().resolve(".idea/runConfigurations/client.xml");
        assertTrue(Files.exists(expected));
        String contents = Files.readString(expected, StandardCharsets.UTF_8);
        assertTrue(contents.contains("MAIN_CLASS_NAME"));
        assertTrue(contents.contains(IdeRunConfigWriter.MARKER));
    }

    @Test
    void writeOverwritesWhenMarkerPresent() throws IOException {
        File rootDir = tmp.toFile();
        Path runConfigsDir = rootDir.toPath().resolve(".idea/runConfigurations");
        Files.createDirectories(runConfigsDir);
        Path existing = runConfigsDir.resolve("client.xml");
        // First-write content with marker — Allay-managed.
        Files.writeString(existing,
                "<component>\n  <!-- " + IdeRunConfigWriter.MARKER + " -->\n  <stale/>\n</component>",
                StandardCharsets.UTF_8);

        IntelliJRunConfigWriter writer = new IntelliJRunConfigWriter();
        writer.write(rootDir, rootDir, sampleSpec(), emptyTokens());

        String contents = Files.readString(existing, StandardCharsets.UTF_8);
        assertFalse(contents.contains("<stale/>"), "stale Allay-owned content replaced");
        assertTrue(contents.contains("MAIN_CLASS_NAME"));
    }

    @Test
    void writeLeavesUserEditedFileAlone() throws IOException {
        File rootDir = tmp.toFile();
        Path runConfigsDir = rootDir.toPath().resolve(".idea/runConfigurations");
        Files.createDirectories(runConfigsDir);
        Path existing = runConfigsDir.resolve("client.xml");
        // No marker — user has taken ownership.
        String userPayload = "<component>\n  <hand-edited/>\n</component>\n";
        Files.writeString(existing, userPayload, StandardCharsets.UTF_8);

        IntelliJRunConfigWriter writer = new IntelliJRunConfigWriter();
        writer.write(rootDir, rootDir, sampleSpec(), emptyTokens());

        assertEquals(userPayload, Files.readString(existing, StandardCharsets.UTF_8),
                "user-edited file untouched (no Allay marker)");
    }

    @Test
    void renderGradleTaskEmitsGradleRunConfiguration() {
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

        String xml = IntelliJRunConfigWriter.render(gradleSpec,
                new IdeRunConfigWriter.ResolvedTokens(List.of(), List.of(), Map.of()));

        assertTrue(xml.contains("type=\"GradleRunConfiguration\""),
                "Gradle launch type, not Application: " + xml);
        assertTrue(xml.contains("<option value=\":runClientAuthenticated\" />"),
                "task name baked into taskNames list: " + xml);
        assertTrue(xml.contains("<!-- " + IdeRunConfigWriter.MARKER + " -->"),
                "managed marker present: " + xml);
        // Application-style fields are NOT emitted in Gradle mode.
        assertFalse(xml.contains("MAIN_CLASS_NAME"),
                "Gradle mode skips main class — Gradle task owns it: " + xml);
        assertFalse(xml.contains("PROGRAM_PARAMETERS"),
                "Gradle mode skips program args: " + xml);
    }

    @Test
    void renderGradleTaskQualifiesTaskPathForSubproject() {
        // AL-013 multi-subproject: gradleProjectPath = ":fabric" → the
        // IDE invocation must be ":fabric:runClientNoMod" (not the
        // root-only ":runClientNoMod" which doesn't resolve when the
        // task lives on a subproject).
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

        String xml = IntelliJRunConfigWriter.render(subprojectSpec,
                new IdeRunConfigWriter.ResolvedTokens(List.of(), List.of(), Map.of()));

        assertTrue(xml.contains("<option value=\":fabric:runClientNoMod\" />"),
                "qualified task path emitted for subprojects: " + xml);
        assertFalse(xml.contains("<option value=\":runClientNoMod\" />"),
                "bare :taskName MUST NOT appear in subproject specs (won't resolve): " + xml);
    }

    @Test
    void isApplicableRequiresIdeaDir() {
        File rootDir = tmp.toFile();
        IntelliJRunConfigWriter writer = new IntelliJRunConfigWriter();
        assertFalse(writer.isApplicable(rootDir, rootDir),
                "no .idea/ → not applicable");

        new File(rootDir, ".idea").mkdirs();
        assertTrue(writer.isApplicable(rootDir, rootDir),
                ".idea/ present → applicable");
    }
}
