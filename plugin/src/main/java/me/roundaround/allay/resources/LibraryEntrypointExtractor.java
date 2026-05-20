package me.roundaround.allay.resources;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pulls entrypoints out of each {@code libBundle} JAR's loader manifest
 * so {@link PopulateModResourcesTask} can fold them into the consumer's
 * own manifest. Pairs with
 * {@link me.roundaround.allay.library.StripLibraryLoaderManifestsTask}:
 * once the library's loader manifest is stripped from the dev classpath,
 * the loader no longer sees the library as its own mod and won't invoke
 * its entrypoints automatically. Folding the entrypoint FQNs into the
 * consumer's manifest restores the bootstrap path without re-introducing
 * the library as a peer mod.
 *
 * <h2>Loader scope</h2>
 *
 * Fabric and Quilt only today. Both share the {@code entrypoints} map
 * shape ({@code {type: [fqn, ...]}}); the values are FQNs that the loader
 * looks up reflectively and invokes via the relevant interface. NeoForge
 * and Forge structure mod bootstrap around {@code @Mod}-annotated class
 * instantiation by the loader, not entrypoint maps — there's no direct
 * "fold this FQN into the consumer manifest" equivalent for those loaders,
 * which is why the strip task above is also Fabric-gated for now.
 */
public final class LibraryEntrypointExtractor {

    private LibraryEntrypointExtractor() {
    }

    /**
     * Walk every input JAR; for each one, read the loader manifest at
     * {@code manifestPath} and merge its {@code entrypoints} into the
     * returned map. Type ordering preserves the per-library declaration
     * order; FQNs within each type dedupe via {@link LinkedHashSet} so
     * a library that lists itself twice (or is listed by two parallel
     * libBundle deps) doesn't get its constructor invoked twice.
     *
     * @param jarFiles        Resolved libBundle JARs.
     * @param manifestPath    JAR-internal path of the loader manifest
     *                        (e.g. {@code fabric.mod.json}).
     * @param loaderId        Active loader id; gates the parse format.
     *                        Returns empty map for any loader other than
     *                        {@code fabric} / {@code quilt}.
     * @return Type → ordered set of FQNs. Empty map when no library
     *         declares an entrypoint or when the loader isn't supported.
     */
    public static Map<String, Set<String>> extract(
            Iterable<java.io.File> jarFiles,
            String manifestPath,
            String loaderId) {
        if (!isFabricLike(loaderId)) {
            return Map.of();
        }
        Map<String, Set<String>> merged = new LinkedHashMap<>();
        for (java.io.File jarFile : jarFiles) {
            if (!jarFile.isFile()) {
                continue;
            }
            try (FileSystem jarFs = FileSystems.newFileSystem(jarFile.toPath(), (ClassLoader) null)) {
                Path manifest = jarFs.getPath(manifestPath);
                if (!Files.isRegularFile(manifest)) {
                    continue;
                }
                String content = Files.readString(manifest);
                Map<String, List<String>> entrypoints = readJsonEntrypoints(content);
                for (Map.Entry<String, List<String>> e : entrypoints.entrySet()) {
                    merged.computeIfAbsent(e.getKey(), k -> new LinkedHashSet<>())
                            .addAll(e.getValue());
                }
            } catch (IOException io) {
                throw new UncheckedIOException(
                        "Failed to read library manifest " + manifestPath + " from " + jarFile,
                        io);
            }
        }
        return merged;
    }

    private static boolean isFabricLike(String loaderId) {
        return "fabric".equals(loaderId) || "quilt".equals(loaderId);
    }

    /**
     * Parse a Fabric / Quilt JSON manifest and return its {@code entrypoints}
     * map flattened to {type → [fqn, ...]}. Each value entry is either a
     * string FQN ({@code "com.example.Main"}) or an object with a
     * {@code value} field ({@code {"value": "...", "adapter": "kotlin"}}).
     * The adapter is preserved by passing the value verbatim — for Fabric,
     * a folded-in entrypoint without an adapter declaration in the consumer
     * manifest is loaded by the default Java adapter; consumers using a
     * different language adapter for their own entrypoints aren't affected.
     */
    private static Map<String, List<String>> readJsonEntrypoints(String manifestContent) {
        if (manifestContent == null || manifestContent.isBlank()) {
            return Map.of();
        }
        JsonElement parsed = JsonParser.parseString(manifestContent);
        if (!parsed.isJsonObject()) {
            return Map.of();
        }
        JsonObject manifest = parsed.getAsJsonObject();
        if (!manifest.has("entrypoints") || !manifest.get("entrypoints").isJsonObject()) {
            return Map.of();
        }
        JsonObject entrypoints = manifest.getAsJsonObject("entrypoints");
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : entrypoints.entrySet()) {
            if (!e.getValue().isJsonArray()) {
                continue;
            }
            JsonArray arr = e.getValue().getAsJsonArray();
            List<String> fqns = new java.util.ArrayList<>();
            for (JsonElement el : arr) {
                if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                    fqns.add(el.getAsString());
                } else if (el.isJsonObject() && el.getAsJsonObject().has("value")
                        && el.getAsJsonObject().get("value").isJsonPrimitive()) {
                    fqns.add(el.getAsJsonObject().get("value").getAsString());
                }
            }
            if (!fqns.isEmpty()) {
                out.put(e.getKey(), fqns);
            }
        }
        return out;
    }
}
