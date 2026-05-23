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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.jar.JarFile;

/**
 * Reads the {@code sass} array from a resolved Forge
 * {@code -userdev.jar}'s {@code config.json}. AL-046 / SPEC §5.20.3.
 *
 * <p>Each entry is a path inside the userdev jar pointing at a
 * {@code .sas} text file (Side Annotation Stripper config). Forge
 * 26.1-62.0.9 ships {@code "sass": ["sas/forge.sas"]} — typically a
 * single file but the field is an array because legacy Forge builds
 * sometimes shipped multiple. NeoForge's userdev config omits the
 * field entirely; this ValueSource returns an empty list in that
 * case, so the SAS step no-ops cleanly for non-Forge loaders.
 *
 * <p>The {@code .sas} file format is a class-name-per-line list
 * (with {@code #} comments) — see
 * {@link me.roundaround.allay.loaderpatch.ApplyForgeSidedAnnotationStrippersTask}
 * for what the mergetool {@code --strip} mode does with each.
 *
 * <p>Config-cache-friendly via the {@link RegularFileProperty} input;
 * a loader-version bump invalidates the CC entry cleanly.
 */
public abstract class LoaderSideAnnotationStrippersValueSource
        implements ValueSource<List<String>, LoaderSideAnnotationStrippersValueSource.Params> {

    public interface Params extends ValueSourceParameters {

        @PathSensitive(PathSensitivity.RELATIVE)
        @Optional
        RegularFileProperty getUserdevJar();
    }

    @Override
    public List<String> obtain() {
        File jar = getParameters().getUserdevJar().getAsFile().getOrNull();
        if (jar == null || !jar.isFile()) {
            return List.of();
        }
        try (JarFile jf = new JarFile(jar)) {
            ZipEntry entry = jf.getEntry("config.json");
            if (entry == null) {
                return List.of();
            }
            try (InputStream in = jf.getInputStream(entry);
                 InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                if (!root.has("sass") || !root.get("sass").isJsonArray()) {
                    return List.of();
                }
                JsonArray sass = root.getAsJsonArray("sass");
                List<String> paths = new ArrayList<>();
                for (JsonElement el : sass) {
                    if (!el.isJsonPrimitive()) continue;
                    String p = el.getAsString();
                    if (p != null && !p.isBlank()) {
                        paths.add(p);
                    }
                }
                return List.copyOf(paths);
            }
        } catch (IOException e) {
            return List.of();
        }
    }
}
