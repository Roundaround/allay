package me.roundaround.allay.game;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class FetchGameJarsTaskTest {

    @TempDir
    File tempDir;

    @Test
    void downloadsAndVerifiesBothJars() throws Exception {
        byte[] clientBytes = "client-jar-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] serverBytes = "server-jar-bytes".getBytes(StandardCharsets.UTF_8);
        String clientSha1 = MojangDownloader.sha1Hex(clientBytes);
        String serverSha1 = MojangDownloader.sha1Hex(serverBytes);

        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/client.jar", exchange -> {
                exchange.sendResponseHeaders(200, clientBytes.length);
                exchange.getResponseBody().write(clientBytes);
                exchange.close();
            });
            server.route("/server.jar", exchange -> {
                exchange.sendResponseHeaders(200, serverBytes.length);
                exchange.getResponseBody().write(serverBytes);
                exchange.close();
            });

            Path metadataPath = tempDir.toPath().resolve("version.json");
            Files.writeString(metadataPath, """
                    {
                      "id": "26.1",
                      "downloads": {
                        "client": {"sha1": "%s", "size": %d, "url": "%s"},
                        "server": {"sha1": "%s", "size": %d, "url": "%s"}
                      }
                    }
                    """.formatted(
                    clientSha1, clientBytes.length, server.urlFor("/client.jar"),
                    serverSha1, serverBytes.length, server.urlFor("/server.jar")));

            FetchGameJarsTask task = newTask();
            File clientOut = new File(tempDir, "client.jar");
            File serverOut = new File(tempDir, "server.jar");
            task.getVersionMetadataFile().set(metadataPath.toFile());
            task.getClientJarFile().set(clientOut);
            task.getServerJarFile().set(serverOut);

            task.fetch();

            assertArrayEquals(clientBytes, Files.readAllBytes(clientOut.toPath()));
            assertArrayEquals(serverBytes, Files.readAllBytes(serverOut.toPath()));
        }
    }

    private FetchGameJarsTask newTask() {
        Project project = ProjectBuilder.builder().build();
        return project.getTasks().register("fetchGameJars", FetchGameJarsTask.class).get();
    }
}
