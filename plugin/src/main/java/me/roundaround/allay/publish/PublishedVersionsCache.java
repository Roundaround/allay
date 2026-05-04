package me.roundaround.allay.publish;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persists the (platform, fullVersion) → published-version-id map at
 * {@code {projectCache}/release/published-versions.json} (SPEC §5.14
 * step 4 of workflow 1). The cache lets workflow 2 (compatibility
 * update) and workflow 3 (description refresh) reference an
 * already-published artifact without re-querying the platform's
 * versions list.
 *
 * <p>IDs are stored as strings even for CurseForge (where the API
 * returns numeric file IDs). Stringifying at the write boundary keeps
 * the JSON shape uniform and avoids a discriminated-record approach
 * for one type difference.
 *
 * <p>Schema:
 * <pre>
 * {
 *   "modrinth:1.0.0+26.1": "abc123XYZ",
 *   "curseforge:1.0.0+26.1": "12345678"
 * }
 * </pre>
 */
public final class PublishedVersionsCache {

    private static final Type SCHEMA = new TypeToken<Map<String, String>>() {
    }.getType();

    private final Path file;
    private final Map<String, String> entries;

    private PublishedVersionsCache(Path file, Map<String, String> entries) {
        this.file = file;
        this.entries = entries;
    }

    public static PublishedVersionsCache open(Path projectCacheDir) throws IOException {
        Path file = projectCacheDir.resolve("release").resolve("published-versions.json");
        if (!Files.isRegularFile(file)) {
            return new PublishedVersionsCache(file, new LinkedHashMap<>());
        }
        Map<String, String> existing = new Gson().fromJson(Files.readString(file), SCHEMA);
        // Defensive: empty/garbage file shouldn't crash a build that's just trying to read.
        return new PublishedVersionsCache(file, existing == null ? new LinkedHashMap<>() : existing);
    }

    /** {@code platform} = {@code "modrinth"} or {@code "curseforge"}; {@code version} is the project's full version. */
    public static String key(String platform, String fullVersion) {
        return platform + ":" + fullVersion;
    }

    public String get(String platform, String fullVersion) {
        return entries.get(key(platform, fullVersion));
    }

    public void put(String platform, String fullVersion, String publishedId) {
        entries.put(key(platform, fullVersion), publishedId);
    }

    /** Persist the cache to disk. Creates the parent directory if missing. */
    public void save() throws IOException {
        Files.createDirectories(file.getParent());
        String json = new GsonBuilder().setPrettyPrinting().create().toJson(entries);
        Files.writeString(file, json);
    }
}
