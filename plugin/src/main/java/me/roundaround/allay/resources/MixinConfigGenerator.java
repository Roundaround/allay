package me.roundaround.allay.resources;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.roundaround.allay.annotations.ScanResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Loader-agnostic mixin-config emission step from SPEC §5.5 step 3.
 * SpongePowered Mixin works the same on every loader Allay supports, so
 * the generated {@code .mixins.json} files are identical regardless of
 * loader; only the manifest-side <em>reference</em> to each config file
 * is per-loader (handled by the {@code ManifestPatcher} for the active
 * profile).
 *
 * <p>For each discovered mixin whose package contains a {@code "mixin"}
 * segment (e.g. {@code com.example.mymod.mixin.client}), a config file
 * named {@code {modId}.{package-with-underscores}.mixins.json} is emitted.
 * If the project already provides that file under its resources dir, the
 * existing top-level keys (e.g. user-set {@code compatibilityLevel}) are
 * preserved; the auto-discovered class names are merged into the env
 * buckets ({@code mixins}/{@code client}/{@code server}) which are
 * rewritten last so they appear in canonical order.
 *
 * <p>Mixins whose package has no {@code "mixin"} segment are silently
 * skipped (they wouldn't have a conventional config file to land in).
 */
public final class MixinConfigGenerator {

    private static final List<String> CANONICAL_ENV_ORDER = List.of("mixins", "client", "server");

    private MixinConfigGenerator() {
    }

    /**
     * @param modId               Used as the filename prefix and (if generating a
     *                            stub) as part of the package field.
     * @param scannedMixins       Map of mixin class FQN → resolved env + targets, from
     *                            {@link ScanResult#mixins()}.
     * @param projectResourcesDir Source resources directory to read pre-existing
     *                            mixin config files from. May be {@code null} if no
     *                            existing files should be honored.
     * @param outputDir           Where merged + generated configs are written.
     * @return The set of filenames written, in package iteration order.
     */
    public static List<String> generate(
            String modId,
            Map<String, ScanResult.MixinInfo> scannedMixins,
            Path projectResourcesDir,
            Path outputDir) throws IOException {

        Map<String, List<MixinEntry>> byPackage = new LinkedHashMap<>();
        for (Map.Entry<String, ScanResult.MixinInfo> entry : scannedMixins.entrySet()) {
            String mixinFqn = entry.getKey();
            int lastDot = mixinFqn.lastIndexOf('.');
            if (lastDot <= 0) {
                continue;
            }
            String pkg = mixinFqn.substring(0, lastDot);
            String simpleName = mixinFqn.substring(lastDot + 1);
            if (!packageHasMixinSegment(pkg)) {
                continue;
            }
            byPackage.computeIfAbsent(pkg, k -> new ArrayList<>())
                    .add(new MixinEntry(simpleName, entry.getValue().env()));
        }

        Files.createDirectories(outputDir);
        List<String> writtenFiles = new ArrayList<>();

        for (Map.Entry<String, List<MixinEntry>> entry : byPackage.entrySet()) {
            String pkg = entry.getKey();
            String filename = filenameFor(modId, pkg);

            JsonObject base = readExistingOrStub(projectResourcesDir, filename, pkg);
            JsonObject finalConfig = mergeEnvBuckets(base, entry.getValue());

            Path target = outputDir.resolve(filename);
            Files.writeString(target,
                    new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(finalConfig));
            writtenFiles.add(filename);
        }
        return writtenFiles;
    }

    static String filenameFor(String modId, String pkg) {
        return modId + "." + pkg.replace('.', '_') + ".mixins.json";
    }

    static boolean packageHasMixinSegment(String pkg) {
        for (String segment : pkg.split("\\.")) {
            if ("mixin".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private static JsonObject readExistingOrStub(Path projectResourcesDir, String filename, String pkg)
            throws IOException {
        if (projectResourcesDir != null) {
            Path existing = projectResourcesDir.resolve(filename);
            if (Files.isRegularFile(existing)) {
                JsonElement parsed = JsonParser.parseString(Files.readString(existing));
                if (parsed.isJsonObject()) {
                    return parsed.getAsJsonObject();
                }
            }
        }
        return stubFor(pkg);
    }

    private static JsonObject stubFor(String pkg) {
        JsonObject stub = new JsonObject();
        stub.addProperty("required", true);
        stub.addProperty("minVersion", "0.8");
        stub.addProperty("package", pkg);
        JsonObject injectors = new JsonObject();
        injectors.addProperty("defaultRequire", 1);
        stub.add("injectors", injectors);
        return stub;
    }

    /**
     * Returns a new JsonObject that preserves every non-env top-level key
     * from {@code base} (in original order) and emits the env buckets last
     * in canonical order ({@code mixins → client → server → other (alpha)}).
     * Existing entries in env buckets are unioned with the discovered ones
     * and re-sorted.
     */
    private static JsonObject mergeEnvBuckets(JsonObject base, List<MixinEntry> discovered) {
        Map<String, Set<String>> buckets = new LinkedHashMap<>();
        // Seed buckets from existing arrays so user-added entries survive.
        for (String envKey : keysIn(base)) {
            JsonElement existingArr = base.get(envKey);
            if (existingArr != null && existingArr.isJsonArray() && isEnvKey(envKey, base)) {
                Set<String> bucket = buckets.computeIfAbsent(envKey, k -> new TreeSet<>());
                for (JsonElement el : existingArr.getAsJsonArray()) {
                    if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                        bucket.add(el.getAsString());
                    }
                }
            }
        }
        // Union with discovered.
        for (MixinEntry m : discovered) {
            buckets.computeIfAbsent(m.env(), k -> new TreeSet<>()).add(m.simpleName());
        }

        JsonObject result = new JsonObject();
        for (String key : keysIn(base)) {
            if (isEnvKey(key, base)) {
                continue;  // skip; we'll re-add in canonical order
            }
            result.add(key, base.get(key));
        }

        for (String env : CANONICAL_ENV_ORDER) {
            if (buckets.containsKey(env) && !buckets.get(env).isEmpty()) {
                JsonArray arr = new JsonArray();
                for (String name : buckets.get(env)) {
                    arr.add(name);
                }
                result.add(env, arr);
            }
        }

        // Other env-shaped keys (anything with an array of strings beyond the canonical
        // three) get appended in alphabetical order. This catches things like
        // "common" or other custom env subcategories some configs use.
        List<String> otherEnvs = new ArrayList<>();
        for (String env : buckets.keySet()) {
            if (!CANONICAL_ENV_ORDER.contains(env) && !buckets.get(env).isEmpty()) {
                otherEnvs.add(env);
            }
        }
        Collections.sort(otherEnvs);
        for (String env : otherEnvs) {
            JsonArray arr = new JsonArray();
            for (String name : buckets.get(env)) {
                arr.add(name);
            }
            result.add(env, arr);
        }

        return result;
    }

    private static List<String> keysIn(JsonObject obj) {
        // JsonObject preserves insertion order; LinkedHashSet over keySet captures it.
        return new ArrayList<>(new LinkedHashSet<>(obj.keySet()));
    }

    /**
     * An "env key" is a top-level key whose value is a JSON array of
     * strings. The canonical names always count; anything else with a
     * matching shape also counts so user-added envs ride along.
     */
    private static boolean isEnvKey(String key, JsonObject obj) {
        if (CANONICAL_ENV_ORDER.contains(key)) {
            return true;
        }
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonArray()) {
            return false;
        }
        for (JsonElement item : el.getAsJsonArray()) {
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                return false;
            }
        }
        return true;
    }

    private record MixinEntry(String simpleName, String env) {
    }
}
