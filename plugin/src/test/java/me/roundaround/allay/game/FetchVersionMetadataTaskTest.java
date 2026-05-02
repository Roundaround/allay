package me.roundaround.allay.game;

import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FetchVersionMetadataTaskTest {

    @TempDir
    File tempDir;

    @Test
    void downloadsAndVerifiesMetadataMatchingManifestEntry() throws Exception {
        byte[] metadataBody = "{\"id\":\"26.1\"}".getBytes(StandardCharsets.UTF_8);
        String sha1 = MojangDownloader.sha1Hex(metadataBody);

        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/26.1.json", exchange -> {
                exchange.sendResponseHeaders(200, metadataBody.length);
                exchange.getResponseBody().write(metadataBody);
                exchange.close();
            });

            Path manifestPath = tempDir.toPath().resolve("manifest.json");
            Files.writeString(manifestPath, """
                    {
                      "latest": {"release": "26.1", "snapshot": "26.1"},
                      "versions": [
                        {"id": "26.1", "type": "release", "url": "%s", "sha1": "%s"}
                      ]
                    }
                    """.formatted(server.urlFor("/26.1.json"), sha1));

            FetchVersionMetadataTask task = newTask();
            File output = new File(tempDir, "version.json");
            task.getManifestFile().set(manifestPath.toFile());
            task.getMinecraftVersion().set("26.1");
            task.getOutputFile().set(output);

            task.fetch();

            assertArrayEquals(metadataBody, Files.readAllBytes(output.toPath()));
        }
    }

    @Test
    void unknownVersionFailsWithHelpfulMessage() throws Exception {
        Path manifestPath = tempDir.toPath().resolve("manifest.json");
        Files.writeString(manifestPath, """
                {
                  "latest": {"release": "26.1", "snapshot": "26.1"},
                  "versions": [
                    {"id": "26.1", "type": "release", "url": "https://example.invalid/26.1.json", "sha1": "abc"}
                  ]
                }
                """);

        FetchVersionMetadataTask task = newTask();
        task.getManifestFile().set(manifestPath.toFile());
        task.getMinecraftVersion().set("99.99");
        task.getOutputFile().set(new File(tempDir, "version.json"));

        GradleException ex = assertThrows(GradleException.class, task::fetch);
        assertTrue(ex.getMessage().contains("99.99"),
                "Error should name the missing version: " + ex.getMessage());
    }

    private FetchVersionMetadataTask newTask() {
        Project project = ProjectBuilder.builder().build();
        return project.getTasks()
                .register("fetchVersionMetadata", FetchVersionMetadataTask.class)
                .get();
    }
}
