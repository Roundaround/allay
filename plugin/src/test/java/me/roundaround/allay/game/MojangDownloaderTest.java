package me.roundaround.allay.game;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MojangDownloaderTest {

    @TempDir
    Path tempDir;

    @Test
    void sha1OfEmptyIsKnownConstant() {
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709",
                MojangDownloader.sha1Hex(new byte[0]));
    }

    @Test
    void verifiedDownloadWritesFileWhenSha1Matches() throws Exception {
        byte[] body = "hello".getBytes();
        String expectedSha1 = MojangDownloader.sha1Hex(body);

        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/file", exchange -> {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });

            Path target = tempDir.resolve("out.bin");
            new MojangDownloader().downloadVerified(
                    URI.create(server.urlFor("/file")), expectedSha1, target);

            assertArrayEquals(body, Files.readAllBytes(target));
        }
    }

    @Test
    void mismatchedSha1ThrowsAndLeavesNoFile() throws Exception {
        byte[] body = "hello".getBytes();
        String wrongSha1 = "0000000000000000000000000000000000000000";

        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/file", exchange -> {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });

            Path target = tempDir.resolve("out.bin");
            IOException ex = assertThrows(IOException.class, () ->
                    new MojangDownloader().downloadVerified(
                            URI.create(server.urlFor("/file")), wrongSha1, target));

            assertTrue(ex.getMessage().contains("SHA-1 mismatch"),
                    "Error should name the failure mode: " + ex.getMessage());
            assertTrue(ex.getMessage().contains(wrongSha1), "Error should include expected hash");
            assertFalse(Files.exists(target), "No file should be written on hash mismatch");
        }
    }

    @Test
    void non200ResponseThrows() throws Exception {
        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/missing", exchange -> {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
            });

            Path target = tempDir.resolve("out.bin");
            IOException ex = assertThrows(IOException.class, () ->
                    new MojangDownloader().downloadVerified(
                            URI.create(server.urlFor("/missing")), "irrelevant", target));
            assertTrue(ex.getMessage().contains("404"));
            assertFalse(Files.exists(target));
        }
    }

    @Test
    void parentDirectoriesAreCreatedOnDemand() throws Exception {
        byte[] body = "ok".getBytes();
        String sha1 = MojangDownloader.sha1Hex(body);

        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/file", exchange -> {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });

            Path nested = tempDir.resolve("a/b/c/out.bin");
            new MojangDownloader().downloadVerified(
                    URI.create(server.urlFor("/file")), sha1, nested);
            assertArrayEquals(body, Files.readAllBytes(nested));
        }
    }
}
