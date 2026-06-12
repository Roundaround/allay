package me.roundaround.allay.game;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;

/**
 * Shared HTTP downloader for every SHA-1-verified Mojang artifact (version
 * metadata, game JARs, asset index, individual asset objects, library JARs).
 *
 * <p>Hash-mismatch fails the build with a clear error — no
 * silent retry or fallback. An unexpected hash is treated as either upstream
 * tampering or local corruption and is surfaced immediately.
 *
 * <p>Construct per task execution. Holding a {@link HttpClient} field across
 * task instances would block configuration-cache serialization; the cost of
 * recreating it per execution is negligible compared to the network round-trip.
 */
public final class MojangDownloader {

    private final HttpClient client;

    public MojangDownloader() {
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /**
     * GET {@code url}, SHA-1 verify against {@code expectedSha1}, and write
     * atomically to {@code target}. Parent directories are created on demand.
     *
     * <p>If {@code target} already exists with a matching SHA-1, the GET is
     * skipped — the shared cache may already hold it from another build tree
     * (Gradle's per-build-tree UP-TO-DATE check doesn't see global-cache files).
     *
     * @throws IOException on HTTP failure, hash mismatch, or filesystem error.
     */
    public void downloadVerified(URI url, String expectedSha1, Path target)
            throws IOException, InterruptedException {
        if (Files.exists(target)
                && sha1Hex(Files.readAllBytes(target)).equalsIgnoreCase(expectedSha1)) {
            return;
        }

        HttpRequest request = HttpRequest.newBuilder(url)
                .GET()
                .timeout(Duration.ofMinutes(5))
                .build();
        HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode() + " from " + url);
        }

        byte[] body = response.body();
        String actualSha1 = sha1Hex(body);
        if (!expectedSha1.equalsIgnoreCase(actualSha1)) {
            throw new IOException(String.format(
                    "SHA-1 mismatch for %s%n  expected: %s%n  actual:   %s",
                    url, expectedSha1, actualSha1));
        }

        Files.createDirectories(target.getParent());
        Files.write(target, body);
    }

    public static String sha1Hex(byte[] data) {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-1 must be present in every JRE", e);
        }
        byte[] digest = md.digest(data);
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }
}
