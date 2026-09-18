package me.roundaround.allay.publish.modrinth;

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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModrinthClientTest {

    @TempDir
    Path tempDir;

    private HttpServer server;
    private int port;
    private final AtomicReference<RecordedRequest> lastRequest = new AtomicReference<>();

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
    void createVersionPostsMultipartWithDataPartAndFileParts() throws Exception {
        registerProject("testmod", "AABBCC11");
        register("/version", 200, "{\"id\":\"abc123XYZ\"}", req -> req.method.equals("POST"));

        Path jar = tempDir.resolve("testmod-0.1.0+26.1.jar");
        Files.writeString(jar, "fake jar bytes");

        ModrinthClient client = client();
        ReleaseMetadata metadata = new ReleaseMetadata(
                "Test Mod 0.1.0+26.1",
                "0.1.0+26.1",
                List.of("26.1"),
                List.of("fabric"),
                "release",
                "Initial release",
                List.of(new ReleaseMetadata.Attachment(jar, "primary")));

        String versionId = client.createVersion("testmod", metadata, List.of());
        assertEquals("abc123XYZ", versionId);

        RecordedRequest req = lastRequest.get();
        assertEquals("POST", req.method);
        assertEquals("/version", req.path);
        assertEquals("test-token", req.authorization,
                "Bare token in Authorization header — NO 'Bearer' prefix");
        assertTrue(req.contentType.startsWith("multipart/form-data; boundary="),
                "Multipart body: " + req.contentType);
        // Body should contain the JSON data + the file bytes.
        assertTrue(req.body.contains("\"project_id\":\"AABBCC11\""),
                "Body has the resolved base62 project_id (not the slug): " + req.body);
        assertTrue(req.body.contains("\"version_number\":\"0.1.0+26.1\""));
        assertTrue(req.body.contains("\"version_type\":\"release\""));
        assertTrue(req.body.contains("\"file_parts\":[\"testmod-0.1.0+26.1.jar\"]"),
                "file_parts lists the JAR's filename: " + req.body);
        assertTrue(req.body.contains("\"primary_file\":\"testmod-0.1.0+26.1.jar\""),
                "primary_file points at the first attachment");
        assertTrue(req.body.contains("\"dependencies\":[]"),
                "dependencies is required server-side — emitted as [] when none: " + req.body);
        assertTrue(req.body.contains("\"featured\":false"),
                "featured is required server-side: " + req.body);
        assertTrue(req.body.contains("fake jar bytes"),
                "JAR bytes present in multipart body");
    }

    @Test
    void createVersionWithMultipleAttachmentsLabelsFirstAsPrimary() throws Exception {
        registerProject("testmod", "AABBCC11");
        register("/version", 200, "{\"id\":\"v1\"}", req -> true);

        Path primary = tempDir.resolve("primary.jar");
        Path sources = tempDir.resolve("primary-sources.jar");
        Files.writeString(primary, "primary");
        Files.writeString(sources, "sources");

        ReleaseMetadata metadata = new ReleaseMetadata(
                "Test", "1.0+26.1", List.of("26.1"), List.of("fabric"), "release", "",
                List.of(
                        new ReleaseMetadata.Attachment(primary, "primary"),
                        new ReleaseMetadata.Attachment(sources, "sources")));

        client().createVersion("testmod", metadata, List.of());

        String body = lastRequest.get().body;
        assertTrue(body.contains("\"primary_file\":\"primary.jar\""),
                "First attachment is primary: " + body);
        assertTrue(body.contains("\"file_parts\":[\"primary.jar\",\"primary-sources.jar\"]"),
                "All attachments listed in declaration order");
    }

    @Test
    void duplicateAttachmentFilenamesRejected() {
        Path a = tempDir.resolve("dup.jar");
        Path b = tempDir.resolve("subdir/dup.jar");
        try {
            Files.createDirectories(b.getParent());
            Files.writeString(a, "x");
            Files.writeString(b, "y");
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        ReleaseMetadata metadata = new ReleaseMetadata(
                "Test", "1.0+26.1", List.of("26.1"), List.of("fabric"), "release", "",
                List.of(new ReleaseMetadata.Attachment(a, "a"),
                        new ReleaseMetadata.Attachment(b, "b")));

        assertThrows(IllegalArgumentException.class,
                () -> client().createVersion("testmod", metadata, List.of()),
                "Duplicate filenames must fail eagerly — multipart parts use filename as field name");
    }

    @Test
    void createVersionSerializesDependencies() throws Exception {
        registerProject("testmod", "PROJ0000");
        registerProject("fabric-api", "P7dRz8AS");
        registerProject("modmenu", "mOgUt4GM");
        register("/version", 200, "{\"id\":\"v1\"}", req -> true);

        Path jar = tempDir.resolve("testmod.jar");
        Files.writeString(jar, "x");

        ReleaseMetadata metadata = new ReleaseMetadata(
                "Test", "1.0+26.1", List.of("26.1"), List.of("fabric"), "release", "",
                List.of(new ReleaseMetadata.Attachment(jar, "primary")));
        List<ModrinthDependency> deps = List.of(
                new ModrinthDependency("fabric-api", "required"),
                new ModrinthDependency("modmenu", "optional"));

        client().createVersion("testmod", metadata, deps);

        // Dependency slugs are resolved to base62 ids too — the dependency
        // project_id field is base62-decoded just like the top-level one.
        String body = lastRequest.get().body;
        assertTrue(body.contains("\"project_id\":\"P7dRz8AS\""), body);
        assertTrue(body.contains("\"dependency_type\":\"required\""));
        assertTrue(body.contains("\"project_id\":\"mOgUt4GM\""), body);
        assertTrue(body.contains("\"dependency_type\":\"optional\""));
        assertTrue(!body.contains("fabric-api"), "Raw slug must not leak into the body: " + body);
    }

    @Test
    void createVersionResolvesProjectSlugToBase62Id() throws Exception {
        // Regression: a dashed slug must not be sent as project_id — Modrinth
        // base62-decodes that body field and rejects the '-'. Allay resolves
        // the slug to its id via GET /project/{slug} first.
        registerProject("invisible-frames", "AABBCCDD");
        register("/version", 200, "{\"id\":\"v1\"}", req -> req.method.equals("POST"));

        Path jar = tempDir.resolve("invisible-frames.jar");
        Files.writeString(jar, "x");
        ReleaseMetadata metadata = new ReleaseMetadata(
                "Invisible Frames 1.0", "1.0+26.1-fabric", List.of("26.1"),
                List.of("fabric"), "release", "",
                List.of(new ReleaseMetadata.Attachment(jar, "primary")));

        client().createVersion("invisible-frames", metadata, List.of());

        String body = lastRequest.get().body;
        assertTrue(body.contains("\"project_id\":\"AABBCCDD\""),
                "Slug resolved to base62 id in body: " + body);
        assertTrue(!body.contains("\"project_id\":\"invisible-frames\""),
                "Raw slug must not appear as project_id: " + body);
    }

    @Test
    void emptyAttachmentsRejected() {
        ReleaseMetadata metadata = new ReleaseMetadata(
                "Test", "1.0", List.of("26.1"), List.of("fabric"), "release", "", List.of());
        assertThrows(IllegalArgumentException.class,
                () -> client().createVersion("testmod", metadata, List.of()));
    }

    @Test
    void patchVersionGameVersionsSendsJsonPatch() throws Exception {
        register("/version/abc", 204, "", req -> req.method.equals("PATCH"));

        client().patchVersionGameVersions("abc", List.of("26.1", "26.1.1", "26.1.2"));

        RecordedRequest req = lastRequest.get();
        assertEquals("PATCH", req.method);
        assertEquals("application/json", req.contentType);
        assertTrue(req.body.contains("\"game_versions\":[\"26.1\",\"26.1.1\",\"26.1.2\"]"));
    }

    @Test
    void patchVersionCompatibilitySendsLoadersOnlyWhenGiven() throws Exception {
        register("/version/abc", 204, "", req -> req.method.equals("PATCH"));

        client().patchVersionCompatibility("abc", List.of("26.1"), List.of("fabric", "quilt"));
        assertTrue(lastRequest.get().body.contains("\"loaders\":[\"fabric\",\"quilt\"]"));

        client().patchVersionCompatibility("abc", List.of("26.1"), null);
        assertTrue(!lastRequest.get().body.contains("loaders"), "null loaders → field omitted");
    }

    @Test
    void getVersionCompatibilityReadsLoadersAndTolerantOfMissingArrays() throws Exception {
        register("/version/abc", 200,
                "{\"id\":\"abc\",\"game_versions\":[\"26.1\"],\"loaders\":[\"fabric\",\"quilt\"]}",
                req -> req.method.equals("GET"));
        ModrinthClient.VersionCompatibility compat = client().getVersionCompatibility("abc");
        assertEquals(List.of("26.1"), compat.gameVersions());
        assertEquals(List.of("fabric", "quilt"), compat.loaders());

        register("/version/bare", 200, "{\"id\":\"bare\"}", req -> req.method.equals("GET"));
        assertEquals(List.of(), client().getVersionCompatibility("bare").loaders());
    }

    @Test
    void patchProjectBodySendsJsonPatch() throws Exception {
        register("/project/testmod", 204, "", req -> req.method.equals("PATCH"));

        client().patchProjectBody("testmod", "# Long-form description body");

        RecordedRequest req = lastRequest.get();
        assertEquals("PATCH", req.method);
        assertTrue(req.body.contains("\"body\":\"# Long-form description body\""));
    }

    @Test
    void getVersionGameVersionsReturnsExistingArray() throws Exception {
        register("/version/abc", 200,
                "{\"id\":\"abc\",\"game_versions\":[\"26.1\",\"26.1.1\"]}",
                req -> req.method.equals("GET"));

        List<String> result = client().getVersionGameVersions("abc");
        assertEquals(List.of("26.1", "26.1.1"), result);
    }

    @Test
    void findVersionIdMatchesByVersionNumber() throws Exception {
        register("/project/testmod/version", 200,
                "[{\"id\":\"v1\",\"version_number\":\"0.1.0\"},"
                        + "{\"id\":\"v2\",\"version_number\":\"0.2.0\"}]",
                req -> req.method.equals("GET"));

        assertEquals("v2", client().findVersionId("testmod", "0.2.0"));
    }

    @Test
    void findVersionIdReturnsNullWhenNoMatch() throws Exception {
        register("/project/testmod/version", 200, "[]", req -> true);
        assertNull(client().findVersionId("testmod", "9.9.9"));
    }

    @Test
    void non2xxResponsePropagatedAsIOException() throws Exception {
        registerProject("testmod", "AABBCC11");
        register("/version", 401, "{\"error\":\"unauthorized\"}", req -> true);

        Path jar = tempDir.resolve("testmod.jar");
        Files.writeString(jar, "x");
        ReleaseMetadata metadata = new ReleaseMetadata(
                "Test", "1.0", List.of("26.1"), List.of("fabric"), "release", "",
                List.of(new ReleaseMetadata.Attachment(jar, "primary")));

        IOException ex = assertThrows(IOException.class,
                () -> client().createVersion("testmod", metadata, List.of()));
        assertTrue(ex.getMessage().contains("401"),
                "Failure message includes the status code: " + ex.getMessage());
    }

    private ModrinthClient client() {
        return new ModrinthClient("http://127.0.0.1:" + port, "test-token");
    }

    /** Stub {@code GET /project/{slugOrId}} to echo a base62 id (slug→id resolution). */
    private void registerProject(String slugOrId, String base62Id) {
        register("/project/" + slugOrId, 200, "{\"id\":\"" + base62Id + "\"}",
                req -> req.method.equals("GET"));
    }

    /** Register a handler that records the incoming request and returns a fixed response. */
    private void register(String path, int status, String responseBody,
                          java.util.function.Predicate<RecordedRequest> assertion) {
        server.createContext(path, exchange -> {
            RecordedRequest req = capture(exchange);
            lastRequest.set(req);
            assertNotNull(req);
            assertTrue(assertion.test(req), "Server-side assertion failed: " + req);
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    private static RecordedRequest capture(HttpExchange exchange) throws IOException {
        RecordedRequest req = new RecordedRequest();
        req.method = exchange.getRequestMethod();
        req.path = exchange.getRequestURI().getPath();
        req.authorization = exchange.getRequestHeaders().getFirst("Authorization");
        req.contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        req.body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        return req;
    }

    private static class RecordedRequest {
        String method;
        String path;
        String authorization;
        String contentType;
        String body;

        @Override
        public String toString() {
            return method + " " + path + " auth=" + authorization + " body-len=" + body.length();
        }
    }
}
