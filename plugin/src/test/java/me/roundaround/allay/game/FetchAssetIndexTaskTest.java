package me.roundaround.allay.game;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FetchAssetIndexTaskTest {

    @TempDir
    File tempDir;

    @Test
    void downloadsIndexNamedByAssetIndexId() throws Exception {
        byte[] indexBody = "{\"objects\":{}}".getBytes(StandardCharsets.UTF_8);
        String sha1 = MojangDownloader.sha1Hex(indexBody);

        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/26.json", exchange -> {
                exchange.sendResponseHeaders(200, indexBody.length);
                exchange.getResponseBody().write(indexBody);
                exchange.close();
            });

            Path metadataPath = tempDir.toPath().resolve("version.json");
            Files.writeString(metadataPath, """
                    {
                      "id": "26.1",
                      "assetIndex": {"id": "26", "sha1": "%s", "size": %d, "totalSize": 1000, "url": "%s"}
                    }
                    """.formatted(sha1, indexBody.length, server.urlFor("/26.json")));

            FetchAssetIndexTask task = newTask();
            File outputDir = new File(tempDir, "indexes");
            task.getVersionMetadataFile().set(metadataPath.toFile());
            task.getOutputDirectory().set(outputDir);

            task.fetch();

            File expected = new File(outputDir, "26.json");
            assertTrue(expected.exists(), "Index file named by assetIndex.id (not minecraft_version)");
            assertArrayEquals(indexBody, Files.readAllBytes(expected.toPath()));
        }
    }

    @Test
    void skipsDownloadWhenCachedFileMatchesHash() throws Exception {
        byte[] indexBody = "{\"objects\":{}}".getBytes(StandardCharsets.UTF_8);
        String sha1 = MojangDownloader.sha1Hex(indexBody);
        AtomicInteger requestCount = new AtomicInteger();

        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/26.json", exchange -> {
                requestCount.incrementAndGet();
                exchange.sendResponseHeaders(200, indexBody.length);
                exchange.getResponseBody().write(indexBody);
                exchange.close();
            });

            Path metadataPath = tempDir.toPath().resolve("version.json");
            Files.writeString(metadataPath, """
                    {
                      "id": "26.1",
                      "assetIndex": {"id": "26", "sha1": "%s", "size": %d, "totalSize": 1000, "url": "%s"}
                    }
                    """.formatted(sha1, indexBody.length, server.urlFor("/26.json")));

            FetchAssetIndexTask task = newTask();
            File outputDir = new File(tempDir, "indexes");
            task.getVersionMetadataFile().set(metadataPath.toFile());
            task.getOutputDirectory().set(outputDir);

            task.fetch();
            assertEquals(1, requestCount.get(), "First fetch hits the server");

            task.fetch();
            assertEquals(1, requestCount.get(),
                    "Second fetch skips the download because cached file already has the right hash");
        }
    }

    private FetchAssetIndexTask newTask() {
        Project project = ProjectBuilder.builder().build();
        return project.getTasks().register("fetchAssetIndex", FetchAssetIndexTask.class).get();
    }
}
