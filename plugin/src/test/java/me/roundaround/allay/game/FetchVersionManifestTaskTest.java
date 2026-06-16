package me.roundaround.allay.game;

import com.sun.net.httpserver.HttpServer;
import org.gradle.api.Project;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FetchVersionManifestTaskTest {

    private static final byte[] BODY =
            "{\"latest\":{\"release\":\"26.1\",\"snapshot\":\"26.2-pre1\"},\"versions\":[]}"
                    .getBytes(StandardCharsets.UTF_8);
    private static final String ETAG = "\"v1\"";

    @TempDir
    File tempDir;

    private HttpServer server;
    private int port;
    private final AtomicInteger requestCount = new AtomicInteger();
    private final AtomicReference<String> lastIfNoneMatch = new AtomicReference<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.createContext("/manifest", exchange -> {
            requestCount.incrementAndGet();
            String ifNoneMatch = exchange.getRequestHeaders().getFirst("If-None-Match");
            lastIfNoneMatch.set(ifNoneMatch);

            if (ETAG.equals(ifNoneMatch)) {
                exchange.sendResponseHeaders(304, -1);
                exchange.close();
                return;
            }

            exchange.getResponseHeaders().set("ETag", ETAG);
            exchange.sendResponseHeaders(200, BODY.length);
            exchange.getResponseBody().write(BODY);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void hasMojangUrlAsConventionalDefault() {
        FetchVersionManifestTask task = newTask();
        assertEquals(FetchVersionManifestTask.MANIFEST_URL, task.getManifestUrl().get());
    }

    @Test
    void firstFetchDownloadsBodyAndPersistsEtag() throws Exception {
        FetchVersionManifestTask task = newTask();
        File output = new File(tempDir, "manifest.json");
        File etag = new File(tempDir, "manifest.json.etag");
        task.getManifestUrl().set("http://127.0.0.1:" + port + "/manifest");
        task.getOutputFile().set(output);
        task.getEtagFile().set(etag);

        task.fetch();

        assertTrue(output.exists(), "manifest body persisted");
        assertEquals(ETAG, Files.readString(etag.toPath()).trim());
        assertNull(lastIfNoneMatch.get(), "first request must not send If-None-Match");
    }

    @Test
    void secondFetchSendsIfNoneMatchAndReceives304() throws Exception {
        FetchVersionManifestTask task = newTask();
        File output = new File(tempDir, "manifest.json");
        File etag = new File(tempDir, "manifest.json.etag");
        task.getManifestUrl().set("http://127.0.0.1:" + port + "/manifest");
        task.getOutputFile().set(output);
        task.getEtagFile().set(etag);

        task.fetch();
        long firstWriteTime = output.lastModified();
        // Wait long enough that mtime would change if the file were rewritten.
        Thread.sleep(20);
        task.fetch();

        assertEquals(2, requestCount.get(), "task hit the server both times");
        assertEquals(ETAG, lastIfNoneMatch.get(), "second request sent stored ETag");
        assertEquals(firstWriteTime, output.lastModified(),
                "304 short-circuit must not rewrite the cached file");
    }

    @Test
    void etagFromMissingCacheTriggersFreshDownload() throws Exception {
        FetchVersionManifestTask task = newTask();
        File output = new File(tempDir, "manifest.json");
        File etag = new File(tempDir, "manifest.json.etag");
        // Etag exists but body doesn't — could happen after a partial delete.
        Files.writeString(etag.toPath(), ETAG);
        task.getManifestUrl().set("http://127.0.0.1:" + port + "/manifest");
        task.getOutputFile().set(output);
        task.getEtagFile().set(etag);

        task.fetch();

        assertTrue(output.exists(), "missing body forces a re-download even when ETag is present");
        assertNull(lastIfNoneMatch.get(),
                "If-None-Match suppressed because cached body was missing");
    }

    @Test
    void offlineWithCacheSkipsNetwork() throws Exception {
        FetchVersionManifestTask task = newTask();
        File output = new File(tempDir, "manifest.json");
        File etag = new File(tempDir, "manifest.json.etag");
        Files.write(output.toPath(), BODY);
        Files.writeString(etag.toPath(), ETAG);
        task.getManifestUrl().set("http://127.0.0.1:" + port + "/manifest");
        task.getOutputFile().set(output);
        task.getEtagFile().set(etag);
        task.getOffline().set(true);

        task.fetch();

        assertEquals(0, requestCount.get(), "offline build must not hit the network");
        assertTrue(output.exists(), "cached manifest left in place");
    }

    @Test
    void networkFailureWithCacheFallsBack() throws Exception {
        FetchVersionManifestTask task = newTask();
        File output = new File(tempDir, "manifest.json");
        File etag = new File(tempDir, "manifest.json.etag");
        Files.write(output.toPath(), BODY);
        Files.writeString(etag.toPath(), ETAG);
        // Point at the server's port AFTER stopping it → connection refused.
        server.stop(0);
        task.getManifestUrl().set("http://127.0.0.1:" + port + "/manifest");
        task.getOutputFile().set(output);
        task.getEtagFile().set(etag);

        // Unreachable network must NOT fail the build when a cached copy exists.
        task.fetch();

        assertTrue(output.exists(), "cached manifest reused after network failure");
        assertEquals(new String(BODY, StandardCharsets.UTF_8),
                Files.readString(output.toPath()), "cached body untouched");
    }

    private FetchVersionManifestTask newTask() {
        Project project = ProjectBuilder.builder().build();
        TaskProvider<FetchVersionManifestTask> provider =
                project.getTasks().register("fetchVersionManifest", FetchVersionManifestTask.class);
        FetchVersionManifestTask task = provider.get();
        assertNotNull(task);
        return task;
    }
}
