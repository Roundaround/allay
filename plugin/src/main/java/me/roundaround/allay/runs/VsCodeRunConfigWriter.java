package me.roundaround.allay.runs;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Emits a VS Code {@code launch.json} entry into
 * {@code {rootProjectDir}/.vscode/launch.json} (SPEC §5.16).
 *
 * <p>Unlike the IntelliJ + Eclipse writers which target one file per
 * config, VS Code stores all configurations in a single
 * {@code configurations} array. The writer:
 *
 * <ol>
 *   <li>Reads the existing {@code launch.json} (or creates the
 *       {@code version: "0.2.0"} skeleton).</li>
 *   <li>Removes any existing entry with the same {@code name} that
 *       carries the {@value IdeRunConfigWriter#JSON_MARKER_FIELD}
 *       marker — that's an Allay-managed config we get to refresh.</li>
 *   <li>Adds the rebuilt entry with the marker set.</li>
 *   <li>Leaves user-authored entries (no marker) untouched, even if
 *       their name happens to collide.</li>
 *   <li>Writes the file back, pretty-printed (2-space indent, matching
 *       VS Code's defaults).</li>
 * </ol>
 *
 * <p>The {@code request: "launch"} + {@code type: "java"} pair is the
 * vscode-java extension's standard Java run-config; the
 * {@code projectName} field steers it at the right Gradle module
 * for classpath resolution. We do NOT emit a {@code classPaths} field —
 * vscode-java + vscode-gradle compute the classpath from the project
 * model.
 */
public final class VsCodeRunConfigWriter implements IdeRunConfigWriter {

    @Override
    public boolean isApplicable(File rootProjectDir, File projectDir) {
        return new File(rootProjectDir, ".vscode").isDirectory();
    }

    @Override
    public Path outputFor(File rootProjectDir, File projectDir, RunConfigSpec spec) {
        if (!isApplicable(rootProjectDir, projectDir)) {
            return null;
        }
        return rootProjectDir.toPath().resolve(".vscode/launch.json");
    }

    @Override
    public void write(
            File rootProjectDir,
            File projectDir,
            RunConfigSpec spec,
            ResolvedTokens tokens) throws IOException {
        Path target = outputFor(rootProjectDir, projectDir, spec);
        if (target == null) {
            return;
        }
        if (spec.launchStyle() == RunConfigSpec.LaunchStyle.GRADLE_TASK) {
            // VS Code's launch.json doesn't have a first-class
            // "invoke this Gradle task" form (it would need the
            // vscode-gradle extension to emit a `type: gradle` entry).
            // For consistency with the IntelliJ + Eclipse Buildship
            // emitters which DO have a first-class Gradle launch type,
            // the cleanest v1 behavior is to skip GRADLE_TASK specs in
            // VS Code launch.json. Users invoke `:{taskName}` via the
            // integrated terminal or the VS Code task picker (the
            // vscode-gradle extension surfaces `./gradlew tasks`
            // automatically).
            return;
        }
        JsonObject root = readOrInit(target);
        JsonArray configs = root.has("configurations") && root.get("configurations").isJsonArray()
                ? root.getAsJsonArray("configurations")
                : new JsonArray();
        if (!root.has("configurations")) {
            root.add("configurations", configs);
        }

        // Strip any prior Allay-managed entry with the same display name.
        List<JsonElement> toRemove = new ArrayList<>();
        for (JsonElement el : configs) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            boolean nameMatches = obj.has("name")
                    && obj.get("name").getAsString().equals(spec.displayName());
            boolean isManaged = obj.has(JSON_MARKER_FIELD)
                    && JSON_MARKER_VALUE.equals(obj.get(JSON_MARKER_FIELD).getAsString());
            if (nameMatches && isManaged) {
                toRemove.add(el);
            }
        }
        toRemove.forEach(configs::remove);

        configs.add(buildEntry(spec, tokens));

        IdeRunConfigWriter.writeFile(
                target,
                new GsonBuilder().setPrettyPrinting().create().toJson(root));
    }

    private static JsonObject readOrInit(Path file) throws IOException {
        if (Files.exists(file)) {
            String text = IdeRunConfigWriter.readFileSafe(file).trim();
            if (!text.isEmpty()) {
                JsonElement parsed = JsonParser.parseString(text);
                if (parsed.isJsonObject()) {
                    JsonObject root = parsed.getAsJsonObject();
                    if (!root.has("version")) {
                        root.addProperty("version", "0.2.0");
                    }
                    return root;
                }
            }
        }
        JsonObject root = new JsonObject();
        root.addProperty("version", "0.2.0");
        return root;
    }

    private static JsonObject buildEntry(RunConfigSpec spec, ResolvedTokens tokens) {
        JsonObject entry = new JsonObject();
        entry.addProperty("type", "java");
        entry.addProperty("name", spec.displayName());
        entry.addProperty("request", "launch");
        entry.addProperty("cwd", "${workspaceFolder}/" + spec.workingDir().getName());
        entry.addProperty("console", "integratedTerminal");
        entry.addProperty("stopOnEntry", false);
        entry.addProperty("mainClass", spec.mainClass());
        entry.addProperty("vmArgs", renderVmArgs(spec, tokens));
        entry.addProperty("args", IntelliJRunConfigWriter.joinArgs(tokens.programArgs()));
        if (!tokens.envVars().isEmpty()) {
            JsonObject env = new JsonObject();
            for (Map.Entry<String, String> e : tokens.envVars().entrySet()) {
                env.addProperty(e.getKey(), e.getValue());
            }
            entry.add("env", env);
        }
        entry.addProperty("projectName", spec.projectName());
        entry.addProperty(JSON_MARKER_FIELD, JSON_MARKER_VALUE);
        return entry;
    }

    private static String renderVmArgs(RunConfigSpec spec, ResolvedTokens tokens) {
        List<String> all = new java.util.ArrayList<>();
        all.addAll(spec.jvmArgs());
        all.addAll(tokens.jvmArgs());
        for (Map.Entry<String, String> e : spec.systemProperties().entrySet()) {
            all.add("-D" + e.getKey() + "=" + e.getValue());
        }
        return IntelliJRunConfigWriter.joinArgs(all);
    }
}
