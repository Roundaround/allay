package me.roundaround.allay.versions;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;

/**
 * Per-user disk cache for the curated version pairings
 * the {@code :allayResolveVersions} task writes. Layout under the
 * Gradle user home:
 *
 * <pre>
 * {gradleUserHome}/caches/allay/versions/
 *   {minecraftVersion}.json
 * </pre>
 *
 * <p>The cache file is plain JSON matching the shape of
 * {@link VersionDefaults.VersionPairing} with a {@code fetchedAt}
 * timestamp sidecar field. Per-MC files (rather than a single
 * table-shaped file) keep the read path trivial: the resolver only
 * needs to know its current {@code minecraft_version} and can locate
 * the relevant file directly. A maintainer who refreshes one MC version
 * doesn't disturb others.
 *
 * <h2>Schema</h2>
 *
 * <pre>{@code
 * {
 *   "minecraftVersion": "26.1",
 *   "fetchedAt": "2026-05-17T19:42:31Z",
 *   "loaders": {
 *     "fabric":   "0.18.5",
 *     "neoforge": "26.1.2.41-beta",
 *     "forge":    "62.0.9"
 *   },
 *   "fabricApi": "0.148.0+26.1.2",
 *   "modMenu":   "18.0.0-alpha.8"
 * }
 * }</pre>
 *
 * <p>Null-valued fields surface as resolution failures — the resolver
 * throws an actionable {@link org.gradle.api.GradleException} directing
 * the user to re-run {@code :allayResolveVersions}.
 *
 * <h2>Configuration-cache notes</h2>
 *
 * <p>The cache file is read at consumer-site time (e.g., inside
 * {@code afterEvaluate} hooks or task-input materialization). Gradle's
 * CC machinery only fingerprints file reads that go through a
 * {@code ValueSource} or its supported APIs — a plain
 * {@code Files.readString} here is NOT a CC input. The trade-off:
 *
 * <ul>
 *   <li>Pro: simple call-site API ({@code Pairing.readOrNull(file)});
 *       no Provider-chain threading.</li>
 *   <li>Con: if a user re-runs {@code :allayResolveVersions} mid-day,
 *       a stale CC entry may still resolve against the previous cache
 *       contents. Maintainer workaround: {@code --no-configuration-cache}
 *       on the next build after a refresh, or {@code --rerun-tasks}.</li>
 * </ul>
 *
 * <p>For projects that store the cache under a shared {@code gradleUserHome}
 * with many concurrent users, this is fine — the cache is curator-
 * maintained, not a build artifact. For the auto-refresh-then-build
 * workflow there's a documented step (re-run with
 * {@code --no-configuration-cache}); making it CC-fingerprinted would
 * require routing the read through a ValueSource and would tangle the
 * resolver-method signature with Gradle types. Trade-off chosen
 * intentionally.
 */
public final class VersionDefaultsCache {
    /**
     * The committed lockfile, relative to the root project directory. Same
     * schema as a cache file; consulted before the per-user cache so a clean
     * checkout resolves {@code latest} to what was current when the branch
     * was cut, and so the read is a real configuration-cache input.
     */
    public static final String LOCKFILE_PATH = "gradle/allay-versions.json";

    /** One parsed cache or lockfile: the MC version it was written for plus its pairing. */
    public record Snapshot(String minecraftVersion, VersionDefaults.VersionPairing pairing) {
    }

    public static Path lockfile(Path rootProjectDir) {
        return rootProjectDir.resolve(LOCKFILE_PATH);
    }

    /**
     * Parse cache/lockfile JSON already read by the caller (a CC-tracked
     * {@code providers.fileContents(...)} read at the consumer site).
     * Returns {@code null} for null/blank input or anything that fails to parse.
     */
    public static Snapshot parseSnapshotOrNull(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonObject root = JsonParser_parseObject(json);
            return new Snapshot(stringOrNull(root, "minecraftVersion"), parsePairing(root));
        } catch (JsonParseException | IllegalStateException e) {
            return null;
        }
    }


    /**
     * Filename pattern matching {@code resolve(...)} below — exposed so
     * the {@code :allayResolveVersions} task can compute the file path
     * the same way the reader does.
     */
    public static String filename(String minecraftVersion) {
        return minecraftVersion + ".json";
    }

    /**
     * Locate the cache file for a given MC version under a given Allay
     * cache root ({@code {gradleUserHome}/caches/allay}). Callers
     * thread the root in so the helper stays free of implicit reads on
     * the Gradle user home — same shape as {@code GameCachePaths}.
     */
    public static Path resolve(Path allayCacheRoot, String minecraftVersion) {
        return allayCacheRoot.resolve("versions").resolve(filename(minecraftVersion));
    }

    /**
     * Read the cache file at {@code path} and return its
     * {@link VersionDefaults.VersionPairing}. Returns {@code null} when
     * the file doesn't exist, fails to parse, or doesn't match the
     * expected schema — the resolver treats that as "no cache override
     * available" and falls through to the static table.
     */
    public static VersionDefaults.VersionPairing readOrNull(Path path) {
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try {
            String json = Files.readString(path, StandardCharsets.UTF_8);
            return parseJson(json);
        } catch (IOException | JsonParseException | IllegalStateException e) {
            // Silent fallback: any cache-read error falls through to the
            // static table. A corrupted cache file shouldn't kill the
            // build; the maintainer re-runs :allayResolveVersions when
            // they notice they're getting stale defaults.
            return null;
        }
    }

    /**
     * Serialize {@code pairing} as the JSON shape documented above and
     * atomically write it to {@code path}. Parent directories are
     * created on demand. Throws {@link UncheckedIOException} on
     * filesystem error — the task surface should surface it as a
     * Gradle failure.
     */
    public static void write(Path path, String minecraftVersion,
                             VersionDefaults.VersionPairing pairing,
                             Instant fetchedAt) {
        // serializeNulls() is load-bearing: it forces null-valued fields
        // to render as explicit JSON null rather than being omitted. Keeps
        // the cache file human-inspectable — a maintainer can see which
        // fields the fetcher couldn't resolve.
        Gson gson = new GsonBuilder()
                .setPrettyPrinting()
                .disableHtmlEscaping()
                .serializeNulls()
                .create();
        JsonObject root = new JsonObject();
        root.addProperty("minecraftVersion", minecraftVersion);
        root.addProperty("fetchedAt", fetchedAt.toString());

        JsonObject loaders = new JsonObject();
        addPropertyOrNull(loaders, "fabric", pairing.loaders().fabric());
        addPropertyOrNull(loaders, "neoforge", pairing.loaders().neoforge());
        addPropertyOrNull(loaders, "forge", pairing.loaders().forge());
        root.add("loaders", loaders);

        addPropertyOrNull(root, "fabricApi", pairing.fabricApi());
        addPropertyOrNull(root, "modMenu", pairing.modMenu());

        try {
            Files.createDirectories(path.getParent());
            // allayResolveVersions registers on every project, so a multi-loader
            // root under parallel execution has several tasks writing this one
            // per-user file at once.
            Path tmp = Files.createTempFile(path.getParent(), path.getFileName().toString(), ".tmp");
            try {
                Files.writeString(tmp, gson.toJson(root), StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write version cache to " + path, e);
        }
    }

    private static VersionDefaults.VersionPairing parseJson(String json) {
        return parsePairing(JsonParser_parseObject(json));
    }

    private static VersionDefaults.VersionPairing parsePairing(JsonObject root) {
        JsonObject loadersObj = root.has("loaders") && root.get("loaders").isJsonObject()
                ? root.getAsJsonObject("loaders")
                : new JsonObject();
        VersionDefaults.LoaderVersions loaders = new VersionDefaults.LoaderVersions(
                stringOrNull(loadersObj, "fabric"),
                stringOrNull(loadersObj, "neoforge"),
                stringOrNull(loadersObj, "forge"));
        return new VersionDefaults.VersionPairing(
                loaders,
                stringOrNull(root, "fabricApi"),
                stringOrNull(root, "modMenu"));
    }

    private static JsonObject JsonParser_parseObject(String json) {
        // Wrap parser to keep the call sites tight + the recovery path
        // ("silently fall back on any parse trouble") centralized.
        return com.google.gson.JsonParser.parseString(json).getAsJsonObject();
    }

    private static String stringOrNull(JsonObject obj, String key) {
        if (!obj.has(key)) return null;
        if (obj.get(key).isJsonNull()) return null;
        if (!obj.get(key).isJsonPrimitive()) return null;
        return obj.get(key).getAsString();
    }

    private static void addPropertyOrNull(JsonObject obj, String key, String value) {
        if (value == null) {
            obj.add(key, com.google.gson.JsonNull.INSTANCE);
        } else {
            obj.addProperty(key, value);
        }
    }

    private VersionDefaultsCache() {
    }
}
