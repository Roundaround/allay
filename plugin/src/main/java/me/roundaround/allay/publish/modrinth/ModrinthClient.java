package me.roundaround.allay.publish.modrinth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.roundaround.allay.publish.ReleaseMetadata;
import me.roundaround.allay.publish.http.MultipartBody;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Thin Modrinth REST client covering the three mod-hosting publish workflows:
 * version create (workflow 1), version patch (workflow 2), project patch
 * (workflow 3), plus a version-by-id lookup helper used to resolve the
 * current {@code game_versions} list for the merge logic.
 *
 * <p>Auth: bare token in the {@code Authorization} header (NOT
 * {@code Bearer X} — Modrinth's convention). Per the upstream docs,
 * Modrinth user tokens look like {@code mrp_…}; we don't enforce the
 * prefix here so future-token-format changes don't require a plugin
 * release.
 *
 * <p>Base URL is configurable so test code can point at a localhost
 * server.
 */
public final class ModrinthClient {

    public static final String DEFAULT_BASE_URL = "https://api.modrinth.com/v2";

    private final String baseUrl;
    private final String token;
    private final HttpClient http;
    // disableHtmlEscaping for cleaner log output + round-trip equality on
    // values containing `=`/`<`/`>` (e.g. version-range strings).
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().create();

    public ModrinthClient(String baseUrl, String token) {
        this.baseUrl = baseUrl;
        this.token = token;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /**
     * Workflow 1: create a new version + upload its files.
     *
     * <p>The first attachment becomes the primary file; subsequent ones
     * are additional files. All attachments must have unique filenames —
     * Modrinth uses the filename as the multipart field name, and a
     * collision would silently lose one part. {@link ReleaseMetadata} is
     * built so this invariant naturally holds (the {@code -sources} suffix
     * keeps the sources JAR distinct from the primary).
     *
     * @param projectIdOrSlug Modrinth project slug or Base62 ID.
     * @param dependencies    Entries to populate the {@code dependencies}
     *                        array; pass empty list when the consumer didn't
     *                        declare any.
     * @return The {@code id} field of the created version (Modrinth Base62 string).
     */
    public String createVersion(
            String projectIdOrSlug,
            ReleaseMetadata metadata,
            List<ModrinthDependency> dependencies) throws IOException, InterruptedException {

        if (metadata.attachments().isEmpty()) {
            throw new IllegalArgumentException("Modrinth version requires at least one attachment");
        }

        // file_parts: every attachment's filename (= the multipart field name).
        // Dedup via LinkedHashSet — duplicates would mean lost files at the API boundary.
        List<String> fileParts = new ArrayList<>();
        Set<String> seen = new java.util.LinkedHashSet<>();
        for (ReleaseMetadata.Attachment a : metadata.attachments()) {
            String name = a.file().getFileName().toString();
            if (!seen.add(name)) {
                throw new IllegalArgumentException(
                        "Duplicate Modrinth attachment filename '" + name
                                + "' — multipart parts must have unique names.");
            }
            fileParts.add(name);
        }
        String primaryFile = fileParts.get(0);

        // Modrinth base62-decodes the project_id BODY field (unlike its
        // URL-path endpoints, which also accept a slug); a slug here fails
        // with "Invalid character '-' in base62 encoding". Resolve slug→id
        // for the version's project and every dependency, caching repeats.
        Map<String, String> idCache = new LinkedHashMap<>();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("project_id", resolveCached(idCache, projectIdOrSlug));
        data.put("name", metadata.displayName());
        data.put("version_number", metadata.versionNumber());
        data.put("version_type", metadata.versionType());
        data.put("loaders", metadata.loaders());
        data.put("game_versions", metadata.gameVersions());
        data.put("file_parts", fileParts);
        data.put("primary_file", primaryFile);
        // Also required server-side; never auto-feature an uploaded version.
        data.put("featured", false);
        if (metadata.changelog() != null && !metadata.changelog().isEmpty()) {
            data.put("changelog", metadata.changelog());
        }
        // `dependencies` is required server-side (no default) — always send it,
        // empty array included, or Modrinth 400s with "missing field dependencies".
        List<ModrinthDependency> resolvedDeps = new ArrayList<>(dependencies.size());
        for (ModrinthDependency dep : dependencies) {
            resolvedDeps.add(new ModrinthDependency(
                    resolveCached(idCache, dep.project_id()), dep.dependency_type()));
        }
        data.put("dependencies", resolvedDeps);

        MultipartBody body = new MultipartBody();
        body.addJsonPart("data", gson.toJson(data));
        for (ReleaseMetadata.Attachment a : metadata.attachments()) {
            String name = a.file().getFileName().toString();
            body.addFilePart(name, name, a.file());
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/version"))
                .header("Authorization", token)
                .header("Content-Type", body.contentType())
                .POST(body.bodyPublisher())
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        ensure2xx("createVersion", response);

        JsonObject parsed = JsonParser.parseString(response.body()).getAsJsonObject();
        if (!parsed.has("id")) {
            throw new IOException("Modrinth createVersion response missing 'id': " + response.body());
        }
        return parsed.get("id").getAsString();
    }

    /**
     * Workflow 2: replace a version's {@code game_versions} list with a
     * pre-computed merged set. The API replaces the array verbatim — Allay's
     * task code does the merge from existing + add - remove + replace.
     */
    public void patchVersionGameVersions(String versionId, List<String> gameVersions)
            throws IOException, InterruptedException {
        patchVersionCompatibility(versionId, gameVersions, null);
    }

    /** Workflow 2: patch a version's {@code game_versions} and, when non-null, its {@code loaders}. */
    public void patchVersionCompatibility(String versionId, List<String> gameVersions, List<String> loaders)
            throws IOException, InterruptedException {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("game_versions", gameVersions);
        if (loaders != null) {
            data.put("loaders", loaders);
        }
        sendJsonPatch("/version/" + versionId, data, "patchVersionCompatibility");
    }

    /**
     * Workflow 3: replace the project's long-form {@code body} (markdown).
     * Handles both slug and Base62 ID for {@code projectIdOrSlug}.
     */
    public void patchProjectBody(String projectIdOrSlug, String body)
            throws IOException, InterruptedException {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("body", body);
        sendJsonPatch("/project/" + projectIdOrSlug, data, "patchProjectBody");
    }

    /** Read the current {@code game_versions} list of a version. */
    public List<String> getVersionGameVersions(String versionId) throws IOException, InterruptedException {
        return getVersionCompatibility(versionId).gameVersions();
    }

    /** A version's current {@code game_versions} + {@code loaders} — what workflow 2's merge starts from. */
    public record VersionCompatibility(List<String> gameVersions, List<String> loaders) {
    }

    public VersionCompatibility getVersionCompatibility(String versionId) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/version/" + versionId))
                .header("Authorization", token)
                .GET()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        ensure2xx("getVersion", response);

        JsonObject parsed = JsonParser.parseString(response.body()).getAsJsonObject();
        return new VersionCompatibility(stringArray(parsed, "game_versions"), stringArray(parsed, "loaders"));
    }

    private static List<String> stringArray(JsonObject obj, String field) {
        if (!obj.has(field) || !obj.get(field).isJsonArray()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (JsonElement el : obj.getAsJsonArray(field)) {
            result.add(el.getAsString());
        }
        return result;
    }

    /**
     * Look up a version by project + version-number string. Used as a
     * fallback when the local {@code published-versions.json} cache is
     * empty. Returns the {@code id} of the matching version, or
     * {@code null} if none was found.
     */
    public String findVersionId(String projectIdOrSlug, String versionNumber)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/project/" + projectIdOrSlug + "/version"))
                .header("Authorization", token)
                .GET()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        ensure2xx("findVersion", response);

        for (JsonElement el : JsonParser.parseString(response.body()).getAsJsonArray()) {
            JsonObject ver = el.getAsJsonObject();
            if (ver.has("version_number")
                    && ver.get("version_number").getAsString().equals(versionNumber)) {
                return ver.get("id").getAsString();
            }
        }
        return null;
    }

    /**
     * Resolve a project slug OR Base62 id to its canonical Base62 id.
     * {@code GET /project/{idOrSlug}} accepts either form and echoes the
     * project's {@code id}, so this is idempotent when passed an id already.
     * Needed because the create-version body's {@code project_id} (and each
     * dependency's {@code project_id}) is base62-decoded server-side.
     */
    public String resolveProjectId(String projectIdOrSlug) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/project/" + projectIdOrSlug))
                .header("Authorization", token)
                .GET()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        ensure2xx("resolveProjectId", response);

        JsonObject parsed = JsonParser.parseString(response.body()).getAsJsonObject();
        if (!parsed.has("id")) {
            throw new IOException("Modrinth project lookup for '" + projectIdOrSlug
                    + "' returned no 'id': " + response.body());
        }
        return parsed.get("id").getAsString();
    }

    private String resolveCached(Map<String, String> cache, String projectIdOrSlug)
            throws IOException, InterruptedException {
        String cached = cache.get(projectIdOrSlug);
        if (cached != null) {
            return cached;
        }
        String resolved = resolveProjectId(projectIdOrSlug);
        cache.put(projectIdOrSlug, resolved);
        return resolved;
    }

    private void sendJsonPatch(String path, Map<String, Object> data, String contextLabel)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .header("Authorization", token)
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(gson.toJson(data)))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        ensure2xx(contextLabel, response);
    }

    private static void ensure2xx(String op, HttpResponse<String> response) throws IOException {
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Modrinth " + op + " failed: HTTP "
                    + response.statusCode() + " — " + response.body());
        }
    }
}
