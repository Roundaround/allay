package me.roundaround.allay.properties;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.roundaround.allay.runs.UserdevRunConfig;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.jar.JarFile;

/**
 * Reads the {@code runs} block from a NeoForge or Forge
 * {@code -userdev.jar}'s {@code config.json} and returns one
 * {@link UserdevRunConfig} per declared run type
 * ({@code client}, {@code server}, {@code clientData}, {@code serverData},
 * …). Sibling to {@link LoaderUserdevLibrariesValueSource}, which reads
 * the {@code libraries} array; this one reads the per-run-type
 * configuration the official toolchain uses to construct dev-time IDE /
 * Gradle run configs.
 *
 * <p>Why this exists: the userdev {@code runs.client.main} field (e.g.
 * {@code net.neoforged.fml.startup.Client} for NeoForge 26.1+) is the
 * authoritative entry point, replacing the older
 * {@code cpw.mods.bootstraplauncher.BootstrapLauncher} chain. Beyond the
 * main class, the runs block carries JVM args
 * ({@code --add-opens java.base/java.lang.invoke=ALL-UNNAMED},
 * {@code --enable-native-access=ALL-UNNAMED}, …), system properties
 * ({@code java.net.preferIPv6Addresses=system}), templated program args
 * ({@code --assetIndex {asset_index}}), and an environment-variable map
 * (e.g. {@code MOD_CLASSES = {source_roots}}) that the loader runtime
 * needs in order to start. None of that survives without parsing this
 * block.
 *
 * <p>Tokens inside string values are NOT resolved here — they're surfaced
 * verbatim and resolved at task-execution time by the consumer of this
 * value source ({@code RunConfigConfigurator}'s
 * {@code UserdevTokenArgProvider}). That keeps the configuration-cache
 * inputs free of build-context-derived absolute paths.
 *
 * <p>Returns an empty map on missing input, missing entry, or any parse
 * error — caller code falls back to {@link me.roundaround.allay.runs.LoaderProfile}
 * defaults. This matches the silent-failure semantics of
 * {@link LoaderUserdevLibrariesValueSource}.
 */
public abstract class LoaderUserdevRunsValueSource
        implements ValueSource<Map<String, UserdevRunConfig>, LoaderUserdevRunsValueSource.Params> {

    public interface Params extends ValueSourceParameters {

        /**
         * The resolved {@code -userdev.jar} file. Marked {@link Optional}
         * because the file provider is permitted to return {@code null}
         * when the detached configuration fails to resolve (stub version
         * in tests, transient network error, etc.); {@link #obtain()}
         * returns an empty map in that case.
         */
        @PathSensitive(PathSensitivity.RELATIVE)
        @Optional
        RegularFileProperty getUserdevJar();
    }

    @Override
    public Map<String, UserdevRunConfig> obtain() {
        File jar = getParameters().getUserdevJar().getAsFile().getOrNull();
        if (jar == null || !jar.isFile()) {
            return Map.of();
        }
        try (JarFile jf = new JarFile(jar)) {
            ZipEntry entry = jf.getEntry("config.json");
            if (entry == null) {
                return Map.of();
            }
            try (InputStream in = jf.getInputStream(entry);
                 InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                if (!root.has("runs") || !root.get("runs").isJsonObject()) {
                    return Map.of();
                }
                JsonObject runs = root.getAsJsonObject("runs");
                Map<String, UserdevRunConfig> result = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> e : runs.entrySet()) {
                    if (!e.getValue().isJsonObject()) continue;
                    UserdevRunConfig parsed = parseRun(e.getValue().getAsJsonObject());
                    if (parsed.isPresent()) {
                        result.put(e.getKey(), parsed);
                    }
                }
                return Map.copyOf(result);
            }
        } catch (IOException e) {
            return Map.of();
        }
    }

    private static UserdevRunConfig parseRun(JsonObject obj) {
        String main = obj.has("main") && obj.get("main").isJsonPrimitive()
                ? obj.get("main").getAsString()
                : null;
        List<String> args = readStringArray(obj, "args");
        List<String> jvmArgs = readStringArray(obj, "jvmArgs");
        Map<String, String> props = readStringMap(obj, "props");
        Map<String, String> env = readStringMap(obj, "env");
        boolean isClient = obj.has("client") && obj.get("client").isJsonPrimitive()
                && obj.get("client").getAsBoolean();
        boolean isServer = obj.has("server") && obj.get("server").isJsonPrimitive()
                && obj.get("server").getAsBoolean();
        return new UserdevRunConfig(main, args, jvmArgs, props, env, isClient, isServer);
    }

    private static List<String> readStringArray(JsonObject obj, String key) {
        if (!obj.has(key) || !obj.get(key).isJsonArray()) return List.of();
        JsonArray arr = obj.getAsJsonArray(key);
        List<String> out = new ArrayList<>(arr.size());
        for (JsonElement el : arr) {
            if (el.isJsonPrimitive()) {
                out.add(el.getAsString());
            }
        }
        return List.copyOf(out);
    }

    private static Map<String, String> readStringMap(JsonObject obj, String key) {
        if (!obj.has(key) || !obj.get(key).isJsonObject()) return Map.of();
        JsonObject child = obj.getAsJsonObject(key);
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : child.entrySet()) {
            if (e.getValue().isJsonPrimitive()) {
                out.put(e.getKey(), e.getValue().getAsString());
            }
        }
        return Map.copyOf(out);
    }
}
