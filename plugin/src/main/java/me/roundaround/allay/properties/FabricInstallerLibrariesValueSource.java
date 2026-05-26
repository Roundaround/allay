package me.roundaround.allay.properties;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;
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
 * Reads the {@code fabric-installer.json} resource from inside a
 * resolved {@code fabric-loader} JAR and returns the {@code libraries.common}
 * + {@code libraries.client} entries as Maven coordinates.
 *
 * <p>Why this exists: {@code fabric-loader-X.Y.Z.pom} is a stub
 * ({@code <packaging>pom</packaging>} with no {@code <dependencies>}).
 * The actual compile-time library list — {@code sponge-mixin}, ASM,
 * {@code mixinextras}, {@code tiny-mappings-parser}, etc. — ships
 * inside the loader JAR at {@code fabric-installer.json}. Without
 * reading that file, every consumer's {@code @Mixin} import fails to
 * resolve because the artifact carrying
 * {@code org.spongepowered.asm.mixin} (sponge-mixin) is never on the
 * classpath.
 *
 * <p>Configuration-cache-friendly: the loader JAR is registered as a
 * fingerprinted {@link RegularFileProperty} input via
 * {@link Params#getFabricLoaderJar()}, so a new loader version
 * invalidates the CC entry cleanly. Loom does the same read at
 * configuration time.
 *
 * <p>Returns an empty list on any I/O or parse error — caller code
 * proceeds as if the loader has no installer libraries (which is the
 * right behavior for non-Fabric loaders that happen to share the same
 * code path).
 */
public abstract class FabricInstallerLibrariesValueSource
        implements ValueSource<List<String>, FabricInstallerLibrariesValueSource.Params> {

    public interface Params extends ValueSourceParameters {

        /**
         * The resolved {@code fabric-loader-X.Y.Z.jar} file. Tracked as
         * a fingerprinted CC input — the JAR's content (specifically
         * {@code fabric-installer.json}) is what determines the library
         * list.
         */
        @PathSensitive(PathSensitivity.RELATIVE)
        RegularFileProperty getFabricLoaderJar();
    }

    @Override
    public List<String> obtain() {
        File jar = getParameters().getFabricLoaderJar().getAsFile().getOrNull();
        if (jar == null || !jar.isFile()) {
            return List.of();
        }
        try (JarFile jf = new JarFile(jar)) {
            ZipEntry entry = jf.getEntry("fabric-installer.json");
            if (entry == null) {
                return List.of();
            }
            try (InputStream in = jf.getInputStream(entry);
                 InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                if (!root.has("libraries") || !root.get("libraries").isJsonObject()) {
                    return List.of();
                }
                JsonObject libs = root.getAsJsonObject("libraries");
                List<String> coords = new ArrayList<>();
                // Common section is required for compile; client adds
                // client-side deps; development adds dev-time-only deps
                // like MixinExtras (bundled as a JiJ at runtime but not
                // on the compile classpath without this).  Server-side
                // libraries are intentionally omitted — they're not on a
                // typical mod's compileClasspath and pulling them
                // complicates resolution for client mods.
                appendNamesFromArray(libs, "common", coords);
                appendNamesFromArray(libs, "client", coords);
                appendNamesFromArray(libs, "development", coords);
                return coords;
            }
        } catch (IOException e) {
            // Best-effort — silent failure → empty list. The caller's
            // resolution chain reports a clearer error than a noisy
            // I/O stack trace would.
            return List.of();
        }
    }

    private static void appendNamesFromArray(JsonObject libraries, String section, List<String> out) {
        if (!libraries.has(section) || !libraries.get(section).isJsonArray()) {
            return;
        }
        JsonArray arr = libraries.getAsJsonArray(section);
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("name") && obj.get("name").isJsonPrimitive()) {
                coordsAdd(out, obj.get("name").getAsString());
            }
        }
    }

    private static void coordsAdd(List<String> out, String coord) {
        if (coord != null && !coord.isBlank()) {
            out.add(coord);
        }
    }
}
