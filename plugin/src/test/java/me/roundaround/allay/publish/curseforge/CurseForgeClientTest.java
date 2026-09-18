package me.roundaround.allay.publish.curseforge;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import me.roundaround.allay.publish.ReleaseMetadata;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CurseForgeClientTest {

    @TempDir
    Path tempDir;

    private HttpServer server;
    private int port;
    private final List<RecordedRequest> requests = new ArrayList<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void uploadVersionWithSingleAttachmentReturnsPrimaryFileIdAsString() throws Exception {
        AtomicInteger nextId = new AtomicInteger(12345678);
        registerUploadFile(nextId);

        Path jar = tempDir.resolve("testmod-0.1.0+26.1.jar");
        Files.writeString(jar, "fake jar bytes");

        ReleaseMetadata metadata = new ReleaseMetadata(
                "Test Mod 0.1.0+26.1",
                "0.1.0+26.1",
                List.of("26.1"),
                List.of("fabric"),
                "release",
                "Initial release",
                List.of(new ReleaseMetadata.Attachment(jar, "primary")));

        String fileId = client().uploadVersion(67890, metadata, List.of(9990, 8000), List.of());
        assertEquals("12345678", fileId,
                "CurseForge file IDs returned as strings to keep cache shape uniform with Modrinth");

        // Single upload — exactly one POST.
        assertEquals(1, requests.size());
        RecordedRequest req = requests.get(0);
        assertEquals("/api/projects/67890/upload-file", req.path);
        assertEquals("test-token", req.apiToken,
                "X-Api-Token header carries the bare token");
        assertTrue(req.body.contains("\"releaseType\":\"release\""));
        assertTrue(req.body.contains("\"gameVersions\":[9990,8000]"),
                "Numeric IDs in gameVersions: " + req.body);
        assertTrue(req.body.contains("\"changelog\":\"Initial release\""));
        assertTrue(req.body.contains("\"changelogType\":\"markdown\""),
                "Changelog tagged as markdown so CF renders it correctly");
        assertTrue(req.body.contains("fake jar bytes"),
                "JAR bytes present in multipart body");
    }

    @Test
    void uploadVersionWithMultipleAttachmentsParentsAdditionalFilesToPrimary() throws Exception {
        AtomicInteger nextId = new AtomicInteger(11111);
        registerUploadFile(nextId);

        Path primary = tempDir.resolve("primary.jar");
        Path sources = tempDir.resolve("primary-sources.jar");
        Files.writeString(primary, "primary");
        Files.writeString(sources, "sources");

        ReleaseMetadata metadata = new ReleaseMetadata(
                "Test", "0.1.0+26.1", List.of("26.1"), List.of("fabric"), "release", "- Fixed crash",
                List.of(
                        new ReleaseMetadata.Attachment(primary, "primary"),
                        new ReleaseMetadata.Attachment(sources, "sources")));

        String fileId = client().uploadVersion(67890, metadata, List.of(9990), List.of());
        assertEquals("11111", fileId);

        // Two POSTs: primary, then child.
        assertEquals(2, requests.size());
        RecordedRequest primaryReq = requests.get(0);
        RecordedRequest childReq = requests.get(1);

        // Primary carries gameVersions; child does not.
        assertTrue(primaryReq.body.contains("\"gameVersions\":[9990]"));
        assertFalse(childReq.body.contains("\"gameVersions\""),
                "Child file omits gameVersions (CF rejects them on parented uploads): " + childReq.body);
        assertTrue(childReq.body.contains("\"parentFileID\":11111"),
                "Child references the primary's ID via parentFileID: " + childReq.body);
        assertTrue(childReq.body.contains("\"displayName\":\"Test (sources)\""),
                "Child's displayName appends the attachment label: " + childReq.body);
        // CF requires changelog on EVERY file — the child must carry it too, else
        // the additional-file upload fails with "missing changelog".
        assertTrue(primaryReq.body.contains("\"changelog\":\"- Fixed crash\""));
        assertTrue(childReq.body.contains("\"changelog\":\"- Fixed crash\""),
                "Child file must carry the changelog (CF requires it on additional files): " + childReq.body);
        assertTrue(childReq.body.contains("\"changelogType\":\"markdown\""), childReq.body);
    }

    @Test
    void uploadVersionSerializesRelations() throws Exception {
        registerUploadFile(new AtomicInteger(42));
        Path jar = tempDir.resolve("a.jar");
        Files.writeString(jar, "x");

        List<CurseForgeRelation> relations = List.of(
                new CurseForgeRelation("fabric-api", "requiredDependency"),
                new CurseForgeRelation("modmenu", "optionalDependency"));
        ReleaseMetadata metadata = new ReleaseMetadata(
                "Test", "1.0", List.of("26.1"), List.of("fabric"), "release", "",
                List.of(new ReleaseMetadata.Attachment(jar, "primary")));

        client().uploadVersion(67890, metadata, List.of(9990), relations);

        String body = requests.get(0).body;
        assertTrue(body.contains("\"slug\":\"fabric-api\""));
        assertTrue(body.contains("\"type\":\"requiredDependency\""));
        assertTrue(body.contains("\"slug\":\"modmenu\""));
        assertTrue(body.contains("\"type\":\"optionalDependency\""));
    }

    @Test
    void tryUpdateFileGameVersionsSucceedsOn200() {
        server.createContext("/api/projects/67890/update-file", exchange -> {
            requests.add(captureRequest(exchange));
            byte[] resp = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });

        assertNull(client().tryUpdateFileGameVersions(67890, 12345, List.of(9990, 9991)));
        String body = requests.get(0).body;
        assertTrue(body.contains("\"fileID\":12345"));
        assertTrue(body.contains("\"gameVersions\":[9990,9991]"));
    }

    @Test
    void tryUpdateFileGameVersionsReturnsReasonOn4xx() {
        server.createContext("/api/projects/67890/update-file", exchange -> {
            requests.add(captureRequest(exchange));
            byte[] resp = "{\"errorCode\":1009}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(400, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });

        // Best-effort: returns the reason rather than throwing — caller logs it with the
        // project URL and falls back to a "manual edit" warning (workflow 2 CF clause).
        String failure = client().tryUpdateFileGameVersions(67890, 12345, List.of(9990));
        assertEquals("HTTP 400: {\"errorCode\":1009}", failure);
    }

    @Test
    void lookupGameVersionIdsResolvesBySlugAndName() throws Exception {
        // CF's response mixes Minecraft versions, loaders, and Java versions
        // in one flat array — the lookup matches by slug OR name.
        server.createContext("/api/game/versions", exchange -> {
            String body = """
                    [
                      {"id": 9990, "slug": "1-21", "name": "1.21"},
                      {"id": 9991, "slug": "1-21-1", "name": "1.21.1"},
                      {"id": 7000, "slug": "fabric", "name": "Fabric"},
                      {"id": 7001, "slug": "neoforge", "name": "NeoForge"},
                      {"id": 8000, "slug": "java-21", "name": "Java 21"}
                    ]
                    """;
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        Map<String, Integer> result = client().lookupGameVersionIds(
                List.of("1.21", "Fabric", "Java 21", "unknown-slug"));

        assertEquals(3, result.size(),
                "Unknown slugs silently dropped: " + result);
        assertEquals(9990, result.get("1.21"));
        assertEquals(7000, result.get("Fabric"));
        assertEquals(8000, result.get("Java 21"));
    }

    @Test
    void lookupResolvesAgainstTheCorrectVersionTypeNotAnInvalidDuplicate() throws Exception {
        // The same MC version exists under both a real "Minecraft 26.1" type and a
        // Bukkit type; sending the Bukkit id (16128) is what CF rejects with 1009.
        server.createContext("/api/game/version-types", exchange -> respond(exchange, """
                [
                  {"id": 1,     "name": "Bukkit",         "slug": "bukkit"},
                  {"id": 75125, "name": "Minecraft 26.1", "slug": "minecraft-26-1"},
                  {"id": 68441, "name": "Modloader",      "slug": "modloader"},
                  {"id": 73247, "name": "Java",           "slug": "java"}
                ]
                """));
        server.createContext("/api/game/versions", exchange -> respond(exchange, """
                [
                  {"id": 16128, "gameVersionTypeID": 1,     "slug": "26-1",    "name": "26.1"},
                  {"id": 9990,  "gameVersionTypeID": 75125, "slug": "26-1",    "name": "26.1"},
                  {"id": 9991,  "gameVersionTypeID": 75125, "slug": "26-1-1",  "name": "26.1.1"},
                  {"id": 7000,  "gameVersionTypeID": 68441, "slug": "fabric",  "name": "Fabric"},
                  {"id": 8000,  "gameVersionTypeID": 73247, "slug": "java-25", "name": "Java 25"}
                ]
                """));

        Map<String, Integer> result = client().lookupGameVersionIds(
                List.of("26.1", "26.1.1", "Fabric", "Java 25"));

        assertEquals(9990, result.get("26.1"),
                "26.1 resolves to the Minecraft-type id, NOT the Bukkit duplicate 16128 (avoids error 1009)");
        assertEquals(9991, result.get("26.1.1"));
        assertEquals(7000, result.get("Fabric"));
        assertEquals(8000, result.get("Java 25"));
    }

    @Test
    void lookupResolvesEnvironmentSlugsAgainstTheEnvironmentType() throws Exception {
        // CF's live shape: the MC type's NAME is bare ("26.3") and only its slug
        // carries the "minecraft-" prefix, and Client/Server live in their own group.
        server.createContext("/api/game/version-types", exchange -> respond(exchange, """
                [
                  {"id": 88556, "name": "26.3",        "slug": "minecraft-26-3"},
                  {"id": 68441, "name": "Modloader",   "slug": "modloader"},
                  {"id": 75208, "name": "Environment", "slug": "environment"}
                ]
                """));
        server.createContext("/api/game/versions", exchange -> respond(exchange, """
                [
                  {"id": 17045, "gameVersionTypeID": 88556, "slug": "26-3",   "name": "26.3"},
                  {"id": 17046, "gameVersionTypeID": 1,     "slug": "26-3",   "name": "26.3"},
                  {"id": 10150, "gameVersionTypeID": 68441, "slug": "neoforge", "name": "NeoForge"},
                  {"id": 9638,  "gameVersionTypeID": 75208, "slug": "client", "name": "Client"},
                  {"id": 9639,  "gameVersionTypeID": 75208, "slug": "server", "name": "Server"}
                ]
                """));

        Map<String, Integer> result = client().lookupGameVersionIds(
                List.of("26.3", "NeoForge", CurseForgeEnvironments.CLIENT, CurseForgeEnvironments.SERVER));

        assertEquals(17045, result.get("26.3"),
                "MC version resolves by the type's slug prefix even when its name is bare");
        assertEquals(10150, result.get("NeoForge"));
        assertEquals(9638, result.get("Client"), "Client resolves to the Environment-group id");
        assertEquals(9639, result.get("Server"), "Server resolves to the Environment-group id");
    }

    @Test
    void environmentSlugNormalizesCasing() {
        assertEquals("Client", CurseForgeEnvironments.slug("client"));
        assertEquals("Server", CurseForgeEnvironments.slug(" SERVER "));
        assertEquals("Both", CurseForgeEnvironments.slug("Both"), "unknown values pass through untouched");
    }

    @Test
    void classifyTypeBucketsByNameOrSlug() {
        assertEquals(CurseForgeClient.TypeClass.MINECRAFT,
                CurseForgeClient.classifyType("Minecraft 26.1", "minecraft-26-1"));
        assertEquals(CurseForgeClient.TypeClass.MODLOADER, CurseForgeClient.classifyType("Modloader", "modloader"));
        assertEquals(CurseForgeClient.TypeClass.JAVA, CurseForgeClient.classifyType("Java", "java"));
        assertEquals(CurseForgeClient.TypeClass.ENVIRONMENT, CurseForgeClient.classifyType("Environment", "environment"));
        assertEquals(CurseForgeClient.TypeClass.OTHER, CurseForgeClient.classifyType("Bukkit", "bukkit"));
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private CurseForgeClient client() {
        return new CurseForgeClient("http://127.0.0.1:" + port, "test-token");
    }

    /**
     * Register an upload-file handler that returns sequential IDs from {@code nextId}
     * for each invocation. CurseForge's upload-file returns {@code {"id": <int>}}.
     */
    private void registerUploadFile(AtomicInteger nextId) {
        server.createContext("/api/projects/67890/upload-file", exchange -> {
            requests.add(captureRequest(exchange));
            int id = nextId.getAndIncrement();
            byte[] resp = ("{\"id\":" + id + "}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
    }

    private static RecordedRequest captureRequest(HttpExchange exchange) throws IOException {
        RecordedRequest req = new RecordedRequest();
        req.method = exchange.getRequestMethod();
        req.path = exchange.getRequestURI().getPath();
        req.apiToken = exchange.getRequestHeaders().getFirst("X-Api-Token");
        req.contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        req.body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        return req;
    }

    private static class RecordedRequest {
        String method;
        String path;
        String apiToken;
        String contentType;
        String body;
    }
}
