package me.roundaround.allay.properties;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.jar.JarFile;

/**
 * Reads the {@code binpatcher} block + {@code binpatches} field from
 * a resolved NeoForge or Forge {@code -userdev.jar}'s
 * {@code config.json}. AL-046 / SPEC §5.20.3.
 *
 * <p>The {@code binpatcher} block declares which Maven coord of the
 * binary-patch CLI tool to run and what argument template to pass
 * it; the {@code binpatches} field gives the path-inside-userdev of
 * the LZMA-compressed binary patch archive. Modern NeoForge ships:
 *
 * <pre>{@code
 * "binpatcher": {
 *     "version": "net.neoforged.installertools:binarypatcher:4.0.12:fatjar",
 *     "args": ["--patch", "--base", "{clean}", "--base-type", "JOINED",
 *              "--output", "{output}", "--patches", "{patch}"]
 * },
 * "binpatches": "patches.lzma"
 * }</pre>
 *
 * <p>Forge userdev uses the same shape with its own tool coord under
 * {@code net.minecraftforge:binarypatcher} and a {@code joined.lzma}
 * archive name. Both shapes parse through this ValueSource — the
 * caller threads the resolved coord into a detached configuration
 * (same pattern other Allay configurators use for NeoForm + JST +
 * installertools) and feeds the patches-file path into
 * {@link me.roundaround.allay.loaderpatch.ExtractBinpatchesTask}.
 *
 * <p>Configuration-cache-friendly via the {@link RegularFileProperty}
 * input on {@link Params#getUserdevJar()}; a loader-version bump
 * invalidates the CC entry cleanly.
 *
 * <p>Returns {@code null} on missing input, missing entry, missing
 * required field, or any parse error — caller code interprets
 * {@code null} as "no binpatch pipeline available" and surfaces a
 * useful error at task time rather than at apply time, since
 * apply-time the userdev jar may not exist yet on cold cache.
 */
public abstract class LoaderBinpatcherConfigValueSource
        implements ValueSource<LoaderBinpatcherConfigValueSource.Result,
                LoaderBinpatcherConfigValueSource.Params> {

    /**
     * Holds the three fields the caller needs to wire the binpatch
     * pipeline. Implements {@link Serializable} explicitly so Gradle's
     * configuration-cache serializer accepts the ValueSource's return
     * value as a value-type (records aren't auto-serializable
     * everywhere CC accepts them).
     */
    public record Result(String binpatcherCoord, List<String> args, String binpatchesPath)
            implements Serializable {
    }

    public interface Params extends ValueSourceParameters {

        /**
         * The resolved {@code -userdev.jar} file. Marked
         * {@link Optional} because the file provider is permitted to
         * return {@code null} when the detached configuration fails
         * to resolve (stub version in tests, transient network error,
         * etc.).
         */
        @PathSensitive(PathSensitivity.RELATIVE)
        @Optional
        RegularFileProperty getUserdevJar();
    }

    @Override
    public Result obtain() {
        File jar = getParameters().getUserdevJar().getAsFile().getOrNull();
        if (jar == null || !jar.isFile()) {
            return null;
        }
        try (JarFile jf = new JarFile(jar)) {
            ZipEntry entry = jf.getEntry("config.json");
            if (entry == null) {
                return null;
            }
            try (InputStream in = jf.getInputStream(entry);
                 InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                if (!root.has("binpatcher") || !root.get("binpatcher").isJsonObject()) {
                    return null;
                }
                JsonObject binpatcher = root.getAsJsonObject("binpatcher");
                JsonElement version = binpatcher.get("version");
                JsonElement args = binpatcher.get("args");
                JsonElement binpatches = root.get("binpatches");
                if (version == null || !version.isJsonPrimitive()
                        || args == null || !args.isJsonArray()
                        || binpatches == null || !binpatches.isJsonPrimitive()) {
                    return null;
                }
                String coord = version.getAsString();
                String path = binpatches.getAsString();
                if (coord == null || coord.isBlank() || path == null || path.isBlank()) {
                    return null;
                }
                List<String> argList = new ArrayList<>();
                for (JsonElement el : (JsonArray) args) {
                    if (!el.isJsonPrimitive()) continue;
                    argList.add(el.getAsString());
                }
                return new Result(coord, List.copyOf(argList), path);
            }
        } catch (IOException e) {
            return null;
        }
    }
}
