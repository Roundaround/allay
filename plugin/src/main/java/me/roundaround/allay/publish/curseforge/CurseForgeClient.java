package me.roundaround.allay.publish.curseforge;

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
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Thin CurseForge upload-API client covering workflow 1 (initial upload)
 * and the best-effort workflow 2 (compatibility update). Workflow 3
 * (description refresh) is intentionally absent — CurseForge's upload
 * API has no project-body PATCH endpoint, so the {@code UpdateCurseForgeDescriptionTask}
 * handles that fallback by writing the rendered markdown to disk and
 * pointing the user at the project page.
 *
 * <p>Auth: {@code X-Api-Token} header. CurseForge tokens are minted at
 * {@code authors-old.curseforge.com/account/api-tokens}.
 *
 * <p>API quirks worth flagging:
 * <ul>
 *   <li>Game versions are <strong>numeric IDs</strong>, not strings.
 *       The {@code gameVersions} array on a single upload commonly mixes
 *       Minecraft version IDs, loader IDs (Fabric/Forge/NeoForge each have
 *       their own ID), and Java version IDs in one flat array. The
 *       {@link #lookupGameVersionIds} method resolves a list of slugs to
 *       IDs in a single request.</li>
 *   <li>Additional files are linked to the primary via {@code parentFileID};
 *       upload the primary first, capture its returned {@code id}, then
 *       upload children with {@code parentFileID = primaryId}.</li>
 *   <li>{@code update-file} accepts a {@code gameVersions} field but its
 *       enforcement of removals has historically been inconsistent — Allay
 *       treats failures as best-effort warnings, not build failures.</li>
 * </ul>
 */
public final class CurseForgeClient {

    public static final String DEFAULT_BASE_URL = "https://minecraft.curseforge.com";

    private final String baseUrl;
    private final String token;
    private final HttpClient http;
    // disableHtmlEscaping keeps user-facing strings (changelog markdown,
    // mod name) intact in the JSON payload — CF's API doesn't need HTML
    // escaping and the escaping makes log output / round-trip equality awkward.
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().create();

    public CurseForgeClient(String baseUrl, String token) {
        this.baseUrl = baseUrl;
        this.token = token;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /**
     * Workflow 1: upload the primary file then each additional file with
     * {@code parentFileID} pointing at the primary's returned ID.
     *
     * @param projectId           Numeric CurseForge project ID.
     * @param gameVersionIds      Pre-resolved CF game-version IDs (MC version
     *                            + loader + Java version, mixed). Use
     *                            {@link #lookupGameVersionIds} to resolve.
     * @param relations           Dependency relations to attach (slugs +
     *                            relationship type).
     * @return The numeric file ID of the PRIMARY upload (string-formatted
     *         so the cache shape stays uniform with Modrinth).
     */
    public String uploadVersion(
            int projectId,
            ReleaseMetadata metadata,
            List<Integer> gameVersionIds,
            List<CurseForgeRelation> relations) throws IOException, InterruptedException {

        if (metadata.attachments().isEmpty()) {
            throw new IllegalArgumentException("CurseForge upload requires at least one attachment");
        }

        // Primary first.
        ReleaseMetadata.Attachment primary = metadata.attachments().get(0);
        int primaryId = uploadFile(projectId, primary, metadata, gameVersionIds, relations, null);

        // Then each additional, parented to the primary.
        for (int i = 1; i < metadata.attachments().size(); i++) {
            ReleaseMetadata.Attachment child = metadata.attachments().get(i);
            // Children inherit the primary's gameVersions implicitly when parentFileID is set —
            // CurseForge rejects gameVersions on a child upload. Pass empty.
            uploadFile(projectId, child, metadata, List.of(), List.of(), primaryId);
        }
        return Integer.toString(primaryId);
    }

    /**
     * Workflow 2 (best-effort): update an already-published file's
     * {@code gameVersions} list. Returns {@code null} on success, else the
     * reason ({@code HTTP <status>: <body>} or the exception) — the caller
     * logs it with the project URL rather than aborting the build. Note the
     * live endpoint answers HTTP 500 even when it has applied the change.
     */
    public String tryUpdateFileGameVersions(int projectId, int fileId, List<Integer> gameVersionIds) {
        try {
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("fileID", fileId);
            meta.put("gameVersions", gameVersionIds);

            MultipartBody body = new MultipartBody();
            body.addJsonPart("metadata", gson.toJson(meta));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/projects/" + projectId + "/update-file"))
                    .header("X-Api-Token", token)
                    .header("Content-Type", body.contentType())
                    .POST(body.bodyPublisher())
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return null;
            }
            return "HTTP " + response.statusCode() + ": " + response.body();
        } catch (IOException | InterruptedException e) {
            // Best-effort — re-interrupting is correct etiquette but we don't propagate.
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return e.toString();
        }
    }

    /**
     * Resolve a list of game-version slugs (e.g. {@code ["26.1", "Fabric", "Java 21"]})
     * to CurseForge numeric IDs in one round trip. Unknown slugs are silently
     * dropped — the upload task logs a warning naming the skipped entries.
     *
     * <p>A single version name/slug can map to MULTIPLE ids under different
     * version types — CurseForge lists e.g. {@code "1.12"} separately under
     * {@code Minecraft 1.12}, {@code Bukkit}, etc. Sending an id from the wrong
     * type triggers HTTP 400 {@code errorCode 1009} ("game version ID … belongs
     * to an invalid dependency"). So each requested slug is resolved against its
     * expected version <em>type</em> ({@code Minecraft} version line for MC
     * versions, {@code Modloader} for loaders, {@code Java} for Java versions),
     * read from {@code /api/game/version-types}; an {@code OTHER}-type match is
     * never used. If the version-types endpoint is unavailable the resolver
     * degrades to the first match (legacy behaviour).
     */
    public Map<String, Integer> lookupGameVersionIds(List<String> slugs)
            throws IOException, InterruptedException {
        Map<Integer, TypeClass> typeClassByTypeId = fetchTypeClasses();
        boolean typesKnown = !typeClassByTypeId.isEmpty();

        HttpResponse<String> response = httpGet("/api/game/versions");
        ensure2xx("lookupGameVersions", response);

        // name + slug → every candidate id with its resolved version-type class.
        Map<String, List<Candidate>> candidates = new LinkedHashMap<>();
        for (JsonElement el : JsonParser.parseString(response.body()).getAsJsonArray()) {
            JsonObject obj = el.getAsJsonObject();
            int id = obj.get("id").getAsInt();
            int typeId = obj.has("gameVersionTypeID") ? obj.get("gameVersionTypeID").getAsInt() : -1;
            Candidate candidate = new Candidate(id, typeClassByTypeId.getOrDefault(typeId, TypeClass.OTHER));
            if (obj.has("slug")) {
                candidates.computeIfAbsent(obj.get("slug").getAsString(), k -> new ArrayList<>()).add(candidate);
            }
            if (obj.has("name")) {
                candidates.computeIfAbsent(obj.get("name").getAsString(), k -> new ArrayList<>()).add(candidate);
            }
        }

        Map<String, Integer> result = new LinkedHashMap<>();
        for (String slug : slugs) {
            Integer id = pickId(candidates.getOrDefault(slug, List.of()),
                    classifyRequestedSlug(slug), typesKnown);
            if (id != null) {
                result.put(slug, id);
            }
        }
        return result;
    }

    /** Pick the id whose version type matches {@code want}; never an {@code OTHER}-type id (the 1009 cause). */
    private static Integer pickId(List<Candidate> candidates, TypeClass want, boolean typesKnown) {
        if (candidates.isEmpty()) {
            return null;
        }
        if (!typesKnown) {
            return candidates.get(0).id();  // no type info — degrade to first match
        }
        for (Candidate c : candidates) {
            if (c.typeClass() == want) {
                return c.id();
            }
        }
        for (Candidate c : candidates) {
            if (c.typeClass() != TypeClass.OTHER) {
                return c.id();  // a recognised type — tolerates a slightly-off `want`
            }
        }
        return null;  // only Bukkit/addon/dependency-type matches → drop rather than 400
    }

    /** Which version type a requested slug is expected to belong to. */
    private static TypeClass classifyRequestedSlug(String slug) {
        String s = slug.trim();
        if (s.regionMatches(true, 0, "Java ", 0, 5)) {
            return TypeClass.JAVA;
        }
        return switch (s.toLowerCase()) {
            case "fabric", "forge", "neoforge", "quilt" -> TypeClass.MODLOADER;
            case "client", "server" -> TypeClass.ENVIRONMENT;
            default -> TypeClass.MINECRAFT;
        };
    }

    /** Read {@code /api/game/version-types}; empty on any failure so resolution degrades gracefully. */
    private Map<Integer, TypeClass> fetchTypeClasses() {
        try {
            HttpResponse<String> response = httpGet("/api/game/version-types");
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return Map.of();
            }
            Map<Integer, TypeClass> map = new HashMap<>();
            for (JsonElement el : JsonParser.parseString(response.body()).getAsJsonArray()) {
                JsonObject obj = el.getAsJsonObject();
                if (!obj.has("id")) {
                    continue;
                }
                String name = obj.has("name") ? obj.get("name").getAsString() : "";
                String slug = obj.has("slug") ? obj.get("slug").getAsString() : "";
                map.put(obj.get("id").getAsInt(), classifyType(name, slug));
            }
            return map;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Map.of();
        } catch (IOException | RuntimeException e) {
            return Map.of();
        }
    }

    /** Bucket a CurseForge version type by its name/slug. */
    static TypeClass classifyType(String name, String slug) {
        String n = name.toLowerCase();
        String s = slug.toLowerCase();
        if (n.equals("java") || s.equals("java")) {
            return TypeClass.JAVA;
        }
        if (n.equals("modloader") || s.equals("modloader")) {
            return TypeClass.MODLOADER;
        }
        if (n.equals("environment") || s.equals("environment")) {
            return TypeClass.ENVIRONMENT;
        }
        if (n.startsWith("minecraft") || s.startsWith("minecraft")) {
            return TypeClass.MINECRAFT;
        }
        return TypeClass.OTHER;
    }

    private HttpResponse<String> httpGet(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .header("X-Api-Token", token)
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    enum TypeClass { MINECRAFT, MODLOADER, JAVA, ENVIRONMENT, OTHER }

    private record Candidate(int id, TypeClass typeClass) {
    }

    private int uploadFile(
            int projectId,
            ReleaseMetadata.Attachment attachment,
            ReleaseMetadata metadata,
            List<Integer> gameVersionIds,
            List<CurseForgeRelation> relations,
            Integer parentFileId) throws IOException, InterruptedException {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("displayName", parentFileId == null
                ? metadata.displayName()
                : metadata.displayName() + " (" + attachment.label() + ")");
        meta.put("releaseType", metadata.versionType());
        // CurseForge requires `changelog` on EVERY file upload, including
        // additional (parented) files — they do NOT inherit it from the
        // primary, and omitting it fails with "missing changelog". So set it
        // on both the primary and each child.
        if (metadata.changelog() != null && !metadata.changelog().isEmpty()) {
            meta.put("changelog", metadata.changelog());
            meta.put("changelogType", "markdown");
        }
        if (parentFileId == null) {
            // gameVersions + relations are primary-only (CF rejects gameVersions on children).
            if (!gameVersionIds.isEmpty()) {
                meta.put("gameVersions", gameVersionIds);
            }
            if (!relations.isEmpty()) {
                Map<String, Object> rel = new LinkedHashMap<>();
                rel.put("projects", relations);
                meta.put("relations", rel);
            }
        } else {
            meta.put("parentFileID", parentFileId);
        }

        MultipartBody body = new MultipartBody();
        body.addJsonPart("metadata", gson.toJson(meta));
        body.addFilePart("file", attachment.file().getFileName().toString(), attachment.file());

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/projects/" + projectId + "/upload-file"))
                .header("X-Api-Token", token)
                .header("Content-Type", body.contentType())
                .POST(body.bodyPublisher())
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        ensure2xx("uploadFile", response);

        JsonObject parsed = JsonParser.parseString(response.body()).getAsJsonObject();
        if (!parsed.has("id")) {
            throw new IOException("CurseForge upload-file response missing 'id': " + response.body());
        }
        return parsed.get("id").getAsInt();
    }

    private static void ensure2xx(String op, HttpResponse<String> response) throws IOException {
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("CurseForge " + op + " failed: HTTP "
                    + response.statusCode() + " — " + response.body());
        }
    }
}
