package me.roundaround.allay.properties;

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
import java.util.zip.ZipEntry;
import java.util.jar.JarFile;

/**
 * Reads the {@code mcp} coordinate from a resolved NeoForge or Forge
 * {@code -userdev.jar}'s {@code config.json}. AL-046 / SPEC §5.20.
 *
 * <p>Both userdev shapes declare which "normalization zip" their
 * patches were generated against:
 *
 * <ul>
 *   <li>NeoForge: {@code "mcp": "net.neoforged:neoform:<version>@zip"}
 *       — the NeoForm zip, NeoForge's MCP-successor toolchain config,
 *       hosted at the NeoForged Maven.</li>
 *   <li>Forge: {@code "mcp": "de.oceanlabs.mcp:mcp_config:<version>@zip"}
 *       — the older MCP config zip, hosted at MinecraftForge's Maven.</li>
 * </ul>
 *
 * Both zips ship a {@code patches/**}{@code /*.java.patch} tree
 * Allay applies between {@code genGameSources} and the loader's own
 * userdev patches to normalize the decompile output's modifier-level
 * details (e.g. {@code private boolean isDown} → {@code boolean isDown})
 * down to the baseline the loader's patches were generated against.
 *
 * <p>Configuration-cache-friendly via the {@link RegularFileProperty}
 * input on {@link Params#getUserdevJar()}; a loader-version bump
 * invalidates the CC entry cleanly.
 *
 * <p>Returns {@code null} on missing input, missing entry, missing
 * {@code mcp} field, or any parse error — caller code interprets
 * {@code null} as "no normalization step needed" (the equivalent of
 * Fabric's pipeline, which has no MCP/NeoForm). Matches the silent-
 * failure semantics of
 * {@link LoaderUserdevLibrariesValueSource}; the launcher dep itself
 * surfaces a clearer version error later if the userdev jar genuinely
 * doesn't resolve.
 */
public abstract class LoaderNormalizationZipCoordValueSource
        implements ValueSource<String, LoaderNormalizationZipCoordValueSource.Params> {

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
    public String obtain() {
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
                if (!root.has("mcp")) {
                    return null;
                }
                JsonElement mcp = root.get("mcp");
                if (!mcp.isJsonPrimitive()) {
                    return null;
                }
                String coord = mcp.getAsString();
                if (coord == null || coord.isBlank()) {
                    return null;
                }
                return coord;
            }
        } catch (IOException e) {
            // Same silent-failure stance as the sibling ValueSource.
            return null;
        }
    }
}
