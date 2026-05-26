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
 * Reads the {@code config.json} resource from inside a resolved
 * NeoForge or Forge {@code -userdev.jar} and returns the
 * {@code libraries} array as Maven coordinates.
 *
 * <p>Why this exists: the published {@code net.neoforged:neoforge:V}
 * and {@code net.minecraftforge:forge:V} modules don't put their API
 * libraries (FML, sponge-mixin, the event bus, ASM, mixinextras, …)
 * onto the consumer's compile classpath through normal variant
 * selection.
 *
 * <p>For NeoForge the libraries live in a {@code modDevApiElements}
 * variant of the published Gradle module — but that variant is
 * shielded behind the explicit capability
 * {@code net.neoforged:neoforge-dependencies}. A plain
 * {@code implementation("net.neoforged:neoforge:V")} only matches
 * variants under the implicit {@code net.neoforged:neoforge} capability,
 * so the {@code modDevApiElements} dependencies never flow in. The
 * classpath ends up with just the {@code universalJar} (NeoForge's
 * own patched-Minecraft+platform classes) and nothing else; any
 * consumer source that imports {@code org.spongepowered.asm.mixin.*}
 * fails to compile.
 *
 * <p>Forge has it worse: its {@code forge-V.pom} is a stub
 * ({@code <packaging>pom</packaging>} with no {@code <dependencies>})
 * and there's no Gradle module published at all.
 *
 * <p>Both loaders <em>do</em> publish a {@code -userdev.jar} classifier
 * containing a {@code config.json} with a {@code libraries} array — the
 * authoritative compile/runtime library list the official toolchain
 * (ModDevGradle / ForgeGradle) reads from. This value source mirrors
 * {@link FabricInstallerLibrariesValueSource}'s pattern against the
 * userdev artifact instead of the loader JAR.
 *
 * <p>Configuration-cache-friendly: the userdev JAR is registered as a
 * fingerprinted {@link RegularFileProperty} input via
 * {@link Params#getUserdevJar()}, so a loader-version bump
 * invalidates the CC entry cleanly.
 *
 * <p>Returns an empty list on missing input, missing entry, or any
 * parse error — caller code proceeds as if the loader has no userdev
 * libraries. This matches the silent-failure semantics of
 * {@link FabricInstallerLibrariesValueSource} and means a stub
 * loader version (functional tests) doesn't fail config-time
 * resolution; the launcher dep itself surfaces the version error
 * later when {@code compileClasspath} resolves.
 */
public abstract class LoaderUserdevLibrariesValueSource
        implements ValueSource<List<String>, LoaderUserdevLibrariesValueSource.Params> {

    public interface Params extends ValueSourceParameters {

        /**
         * The resolved {@code -userdev.jar} file. Marked
         * {@link Optional} because the file provider is permitted to
         * return {@code null} when the detached configuration fails
         * to resolve (stub version in tests, transient network error,
         * etc.); {@link #obtain()} returns an empty list in that case.
         */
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
                if (!root.has("libraries") || !root.get("libraries").isJsonArray()) {
                    return List.of();
                }
                JsonArray libs = root.getAsJsonArray("libraries");
                List<String> coords = new ArrayList<>();
                for (JsonElement el : libs) {
                    if (!el.isJsonPrimitive()) continue;
                    String coord = el.getAsString();
                    if (coord != null && !coord.isBlank()) {
                        coords.add(coord);
                    }
                }

                // Forge's config.json declares compile-only deps
                // (e.g. mixinextras-common) separately from the
                // main libraries list because the loader-specific
                // wrapper (mixinextras-forge) is a thin JiJ with
                // no compile-time classes. NeoForge doesn't use
                // this section — it bundles the full classes in its
                // loader-specific artifact.
                if (root.has("extraDependencies") && root.get("extraDependencies").isJsonObject()) {
                    JsonObject extra = root.getAsJsonObject("extraDependencies");
                    if (extra.has("compileOnly") && extra.get("compileOnly").isJsonArray()) {
                        for (JsonElement el : extra.getAsJsonArray("compileOnly")) {
                            if (!el.isJsonPrimitive()) continue;
                            String coord = el.getAsString();
                            if (coord != null && !coord.isBlank()) {
                                coords.add(coord);
                            }
                        }
                    }
                }

                return coords;
            }
        } catch (IOException e) {
            // Best-effort — silent failure → empty list. The caller's
            // resolution chain (the launcher dep itself, on
            // compileClasspath) reports a clearer error than a noisy
            // I/O stack trace would.
            return List.of();
        }
    }
}
