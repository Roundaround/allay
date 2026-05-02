package me.roundaround.allay.game;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FetchAssetWorkActionTest {

    @TempDir
    Path tempDir;

    @Test
    void downloadsAndStoresAtContentAddressedPath() throws Exception {
        byte[] body = "asset-content".getBytes(StandardCharsets.UTF_8);
        String hash = MojangDownloader.sha1Hex(body);

        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/" + hash.substring(0, 2) + "/" + hash, exchange -> {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });

            FetchAssetWorkAction.fetchOne(hash, server.urlFor(""), tempDir);

            Path expected = tempDir.resolve(hash.substring(0, 2)).resolve(hash);
            assertArrayEquals(body, Files.readAllBytes(expected));
        }
    }

    @Test
    void skipsWhenCachedFileAlreadyHashesCorrect() throws Exception {
        byte[] body = "asset-content".getBytes(StandardCharsets.UTF_8);
        String hash = MojangDownloader.sha1Hex(body);
        AtomicInteger requestCount = new AtomicInteger();

        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/" + hash.substring(0, 2) + "/" + hash, exchange -> {
                requestCount.incrementAndGet();
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });

            // Pre-populate the cache.
            Path cached = tempDir.resolve(hash.substring(0, 2)).resolve(hash);
            Files.createDirectories(cached.getParent());
            Files.write(cached, body);

            FetchAssetWorkAction.fetchOne(hash, server.urlFor(""), tempDir);

            assertEquals(0, requestCount.get(),
                    "Cached file with correct hash should suppress the download");
        }
    }

    @Test
    void redownloadsWhenCachedFileHashesWrong() throws Exception {
        byte[] body = "asset-content".getBytes(StandardCharsets.UTF_8);
        String hash = MojangDownloader.sha1Hex(body);
        AtomicInteger requestCount = new AtomicInteger();

        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/" + hash.substring(0, 2) + "/" + hash, exchange -> {
                requestCount.incrementAndGet();
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });

            // Pre-populate with wrong content.
            Path cached = tempDir.resolve(hash.substring(0, 2)).resolve(hash);
            Files.createDirectories(cached.getParent());
            Files.write(cached, "wrong content".getBytes(StandardCharsets.UTF_8));

            FetchAssetWorkAction.fetchOne(hash, server.urlFor(""), tempDir);

            assertEquals(1, requestCount.get(), "Wrong-hash cached file should be re-downloaded");
            assertArrayEquals(body, Files.readAllBytes(cached));
        }
    }

    @Test
    void rejectsShortHash() {
        assertThrows(IllegalArgumentException.class, () ->
                FetchAssetWorkAction.fetchOne("a", "http://localhost", tempDir));
    }

    @Test
    void serverFailureBubblesAsIOException() throws Exception {
        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/de/deadbeef00", exchange -> {
                exchange.sendResponseHeaders(500, -1);
                exchange.close();
            });

            assertThrows(IOException.class, () ->
                    FetchAssetWorkAction.fetchOne("deadbeef00", server.urlFor(""), tempDir));
        }
    }
}
