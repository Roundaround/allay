package me.roundaround.allay.game;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResolveGameLibrariesTaskTest {

    @TempDir
    File tempDir;

    @Test
    void downloadsLibrariesToMavenLayoutAndListsNatives() throws Exception {
        byte[] coreBytes = "core-jar".getBytes(StandardCharsets.UTF_8);
        byte[] nativeBytes = "native-jar".getBytes(StandardCharsets.UTF_8);
        String coreSha = MojangDownloader.sha1Hex(coreBytes);
        String nativeSha = MojangDownloader.sha1Hex(nativeBytes);

        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/core.jar", exchange -> {
                exchange.sendResponseHeaders(200, coreBytes.length);
                exchange.getResponseBody().write(coreBytes);
                exchange.close();
            });
            server.route("/native.jar", exchange -> {
                exchange.sendResponseHeaders(200, nativeBytes.length);
                exchange.getResponseBody().write(nativeBytes);
                exchange.close();
            });

            String currentOs = RuleEvaluator.OsInfo.current().name();
            Path metadataPath = tempDir.toPath().resolve("version.json");
            Files.writeString(metadataPath, """
                    {
                      "id": "26.1",
                      "libraries": [
                        {
                          "name": "com.example:core:1.0",
                          "downloads": {
                            "artifact": {"path": "com/example/core/1.0/core-1.0.jar", "sha1": "%s", "size": %d, "url": "%s"}
                          }
                        },
                        {
                          "name": "com.example:lib-natives-%s:1.0",
                          "downloads": {
                            "artifact": {"path": "com/example/lib/1.0/lib-1.0-natives-%s.jar", "sha1": "%s", "size": %d, "url": "%s"}
                          },
                          "rules": [{"action": "allow", "os": {"name": "%s"}}]
                        },
                        {
                          "name": "com.example:other-natives-bogus:1.0",
                          "downloads": {
                            "artifact": {"path": "com/example/other/1.0/other-1.0-natives-bogus.jar", "sha1": "deadbeef", "size": 0, "url": "https://example.invalid/never.jar"}
                          },
                          "rules": [{"action": "allow", "os": {"name": "haiku"}}]
                        }
                      ]
                    }
                    """.formatted(
                    coreSha, coreBytes.length, server.urlFor("/core.jar"),
                    currentOs, currentOs, nativeSha, nativeBytes.length, server.urlFor("/native.jar"), currentOs));

            ResolveGameLibrariesTask task = newTask();
            File libsDir = new File(tempDir, "libraries");
            File nativeList = new File(tempDir, "natives-list.txt");
            task.getVersionMetadataFile().set(metadataPath.toFile());
            task.getLibrariesDirectory().set(libsDir);
            task.getNativeJarsListFile().set(nativeList);

            task.resolve();

            File expectedCore = new File(libsDir, "com/example/core/1.0/core-1.0.jar");
            File expectedNative = new File(libsDir,
                    "com/example/lib/1.0/lib-1.0-natives-" + currentOs + ".jar");
            assertTrue(expectedCore.exists(), "Core JAR downloaded");
            assertArrayEquals(coreBytes, Files.readAllBytes(expectedCore.toPath()));
            assertTrue(expectedNative.exists(), "Allowed native JAR downloaded");
            assertArrayEquals(nativeBytes, Files.readAllBytes(expectedNative.toPath()));

            // The third library (haiku-only) is rule-rejected and must not be touched —
            // its URL points at example.invalid so a download attempt would fail loudly.
            File bogus = new File(libsDir, "com/example/other/1.0/other-1.0-natives-bogus.jar");
            assertFalse(bogus.exists(), "Disallowed library should not be downloaded");

            String nativesListing = Files.readString(nativeList.toPath());
            assertTrue(nativesListing.contains("lib-1.0-natives-" + currentOs + ".jar"),
                    "Native list contains the allowed native JAR path: " + nativesListing);
            assertFalse(nativesListing.contains("other-1.0-natives-bogus.jar"),
                    "Native list excludes rule-rejected natives");
        }
    }

    @Test
    void emptyLibrariesProducesEmptyListing() throws Exception {
        Path metadataPath = tempDir.toPath().resolve("version.json");
        Files.writeString(metadataPath, "{\"id\":\"26.1\",\"libraries\":[]}");

        ResolveGameLibrariesTask task = newTask();
        task.getVersionMetadataFile().set(metadataPath.toFile());
        task.getLibrariesDirectory().set(new File(tempDir, "libraries"));
        File nativeList = new File(tempDir, "natives-list.txt");
        task.getNativeJarsListFile().set(nativeList);

        task.resolve();

        assertTrue(nativeList.exists());
        assertTrue(Files.readString(nativeList.toPath()).isEmpty());
    }

    private ResolveGameLibrariesTask newTask() {
        Project project = ProjectBuilder.builder().build();
        return project.getTasks().register("resolveGameLibraries", ResolveGameLibrariesTask.class).get();
    }
}
