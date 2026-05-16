package me.roundaround.allay.runs;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VsCodeRunConfigWriterTest {

    @TempDir Path tmp;

    private static RunConfigSpec spec(String displayName) {
        return new RunConfigSpec(
                "runClient", displayName, "Launch client.",
                RunConfigSpec.Kind.CLIENT,
                "net.fabricmc.loader.impl.launch.knot.KnotClient",
                new File("/some/run"),
                List.of("-Xmx2G"),
                List.of(),
                Map.of("activeVariant", "BASE"),
                Map.of(),
                List.of("--gameDir", "/some/run"),
                "runtimeClasspath",
                "test-mod.main",
                "test-mod");
    }

    private static IdeRunConfigWriter.ResolvedTokens tokens() {
        return new IdeRunConfigWriter.ResolvedTokens(
                List.of("--gameDir", "/some/run"),
                List.of(),
                Map.of("MOD_CLASSES", "/a"));
    }

    private static JsonObject readLaunch(Path file) throws IOException {
        return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                .getAsJsonObject();
    }

    @Test
    void writesSkeletonWhenLaunchJsonAbsent() throws IOException {
        File rootDir = tmp.toFile();
        new File(rootDir, ".vscode").mkdirs();

        VsCodeRunConfigWriter writer = new VsCodeRunConfigWriter();
        writer.write(rootDir, rootDir, spec("client"), tokens());

        Path launchJson = rootDir.toPath().resolve(".vscode/launch.json");
        JsonObject root = readLaunch(launchJson);
        assertEquals("0.2.0", root.get("version").getAsString(), "version skeleton present");

        JsonArray configs = root.getAsJsonArray("configurations");
        assertEquals(1, configs.size(), "one Allay-managed config");

        JsonObject entry = configs.get(0).getAsJsonObject();
        assertEquals("java", entry.get("type").getAsString());
        assertEquals("client", entry.get("name").getAsString());
        assertEquals("launch", entry.get("request").getAsString());
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotClient",
                entry.get("mainClass").getAsString());
        assertEquals("test-mod", entry.get("projectName").getAsString());
        assertEquals("integratedTerminal", entry.get("console").getAsString());

        assertEquals(IdeRunConfigWriter.JSON_MARKER_VALUE,
                entry.get(IdeRunConfigWriter.JSON_MARKER_FIELD).getAsString(),
                "managed marker present");

        // VM args carry both spec.jvmArgs (-Xmx2G) and the activeVariant
        // system property serialized as -DactiveVariant=BASE.
        String vmArgs = entry.get("vmArgs").getAsString();
        assertTrue(vmArgs.contains("-Xmx2G"));
        assertTrue(vmArgs.contains("-DactiveVariant=BASE"));

        JsonObject env = entry.getAsJsonObject("env");
        assertNotNull(env);
        assertEquals("/a", env.get("MOD_CLASSES").getAsString());
    }

    @Test
    void replacesPriorAllayManagedEntryWithSameName() throws IOException {
        File rootDir = tmp.toFile();
        Path vscodeDir = rootDir.toPath().resolve(".vscode");
        Files.createDirectories(vscodeDir);
        Path launchJson = vscodeDir.resolve("launch.json");

        // Pre-existing file: one user entry + one stale Allay-managed entry.
        Files.writeString(launchJson, """
                {
                  "version": "0.2.0",
                  "configurations": [
                    {
                      "type": "java",
                      "name": "user-cli",
                      "request": "launch",
                      "mainClass": "user.Main"
                    },
                    {
                      "type": "java",
                      "name": "client",
                      "request": "launch",
                      "mainClass": "stale.Main",
                      "_allay": "managed"
                    }
                  ]
                }
                """, StandardCharsets.UTF_8);

        VsCodeRunConfigWriter writer = new VsCodeRunConfigWriter();
        writer.write(rootDir, rootDir, spec("client"), tokens());

        JsonObject root = readLaunch(launchJson);
        JsonArray configs = root.getAsJsonArray("configurations");
        assertEquals(2, configs.size(), "user entry preserved + Allay entry refreshed");

        // Iterate to find the managed one.
        JsonObject managed = null;
        JsonObject userEntry = null;
        for (JsonElement el : configs) {
            JsonObject obj = el.getAsJsonObject();
            if ("client".equals(obj.get("name").getAsString())) {
                managed = obj;
            } else {
                userEntry = obj;
            }
        }
        assertNotNull(managed);
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotClient",
                managed.get("mainClass").getAsString(),
                "stale entry replaced with refreshed Allay entry");

        assertNotNull(userEntry);
        assertEquals("user-cli", userEntry.get("name").getAsString());
        assertEquals("user.Main", userEntry.get("mainClass").getAsString(),
                "user-authored entry untouched");
        assertFalse(userEntry.has(IdeRunConfigWriter.JSON_MARKER_FIELD));
    }

    @Test
    void leavesUnmarkedSameNameEntryAlone() throws IOException {
        File rootDir = tmp.toFile();
        Path vscodeDir = rootDir.toPath().resolve(".vscode");
        Files.createDirectories(vscodeDir);
        Path launchJson = vscodeDir.resolve("launch.json");

        // User has hand-authored an entry named "client" without the
        // marker — they own it. Allay should add a parallel entry rather
        // than clobbering the user one.
        Files.writeString(launchJson, """
                {
                  "version": "0.2.0",
                  "configurations": [
                    {
                      "type": "java",
                      "name": "client",
                      "request": "launch",
                      "mainClass": "user.OwnsClient"
                    }
                  ]
                }
                """, StandardCharsets.UTF_8);

        VsCodeRunConfigWriter writer = new VsCodeRunConfigWriter();
        writer.write(rootDir, rootDir, spec("client"), tokens());

        JsonObject root = readLaunch(launchJson);
        JsonArray configs = root.getAsJsonArray("configurations");
        assertEquals(2, configs.size(),
                "user entry preserved AND Allay entry added (collision is on the user, not Allay)");
    }

    @Test
    void gradleTaskSpecSkipsEmission() throws IOException {
        File rootDir = tmp.toFile();
        new File(rootDir, ".vscode").mkdirs();

        RunConfigSpec gradleSpec = new RunConfigSpec(
                "runClientAuthenticated",
                "client (authenticated)",
                "Auth-mode launch.",
                RunConfigSpec.Kind.CLIENT, "ignored.Main", new File("run"),
                List.of(), List.of(), Map.of(), Map.of(), List.of(),
                "runtimeClasspath", "module", "test-mod",
                RunConfigSpec.LaunchStyle.GRADLE_TASK);

        VsCodeRunConfigWriter writer = new VsCodeRunConfigWriter();
        writer.write(rootDir, rootDir, gradleSpec, tokens());

        Path launchJson = rootDir.toPath().resolve(".vscode/launch.json");
        // VS Code skips GRADLE_TASK specs (no first-class Gradle launch in
        // vanilla launch.json). The file shouldn't appear just from a
        // skipped spec.
        assertFalse(Files.exists(launchJson),
                "no launch.json created for GRADLE_TASK-only specs: " + launchJson);
    }

    @Test
    void isApplicableRequiresVscodeDir() {
        File rootDir = tmp.toFile();
        VsCodeRunConfigWriter writer = new VsCodeRunConfigWriter();
        assertFalse(writer.isApplicable(rootDir, rootDir));

        new File(rootDir, ".vscode").mkdirs();
        assertTrue(writer.isApplicable(rootDir, rootDir));
    }
}
