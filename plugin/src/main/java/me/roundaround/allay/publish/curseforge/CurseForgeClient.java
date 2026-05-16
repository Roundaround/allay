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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Thin CurseForge upload-API client covering workflow 1 (initial upload)
 * and the best-effort workflow 2 (compatibility update). Workflow 3
 * (description refresh) is intentionally absent — CurseForge's upload
 * API has no project-body PATCH endpoint, so the {@code UpdateDescriptionTask}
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
     * {@code gameVersions} list. Returns true on success, false on any
     * error — the caller logs the project URL + new version set on
     * failure rather than aborting the build (SPEC §5.14 workflow 2,
     * CurseForge clause).
     */
    public boolean tryUpdateFileGameVersions(int projectId, int fileId, List<Integer> gameVersionIds) {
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
            return response.statusCode() >= 200 && response.statusCode() < 300;
        } catch (IOException | InterruptedException e) {
            // Best-effort — re-interrupting is correct etiquette but we don't propagate.
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    /**
     * Resolve a list of game-version slugs (e.g. {@code ["1.21", "Fabric", "Java 21"]})
     * to CurseForge numeric IDs in one round trip. Unknown slugs are
     * silently dropped — the upload task logs a warning naming the
     * skipped entries.
     */
    public Map<String, Integer> lookupGameVersionIds(List<String> slugs)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/game/versions"))
                .header("X-Api-Token", token)
                .GET()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        ensure2xx("lookupGameVersions", response);

        // The endpoint returns a flat array of {id, name, slug, gameVersionTypeID}.
        // We match by name OR slug to be friendly to either form the consumer used.
        TreeMap<String, Integer> bySlug = new TreeMap<>();
        TreeMap<String, Integer> byName = new TreeMap<>();
        for (JsonElement el : JsonParser.parseString(response.body()).getAsJsonArray()) {
            JsonObject obj = el.getAsJsonObject();
            int id = obj.get("id").getAsInt();
            if (obj.has("slug")) bySlug.put(obj.get("slug").getAsString(), id);
            if (obj.has("name")) byName.put(obj.get("name").getAsString(), id);
        }

        Map<String, Integer> result = new LinkedHashMap<>();
        for (String slug : slugs) {
            Integer id = bySlug.get(slug);
            if (id == null) id = byName.get(slug);
            if (id != null) {
                result.put(slug, id);
            }
        }
        return result;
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
        if (parentFileId == null) {
            // gameVersions only valid on the primary — children inherit.
            if (!gameVersionIds.isEmpty()) {
                meta.put("gameVersions", gameVersionIds);
            }
            if (metadata.changelog() != null && !metadata.changelog().isEmpty()) {
                meta.put("changelog", metadata.changelog());
                meta.put("changelogType", "markdown");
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
