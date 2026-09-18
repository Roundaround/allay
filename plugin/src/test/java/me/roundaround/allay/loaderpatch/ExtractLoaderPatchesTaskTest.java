package me.roundaround.allay.loaderpatch;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Prefix-resolution coverage for {@link ExtractLoaderPatchesTask}. The
 * patch-root prefix is read from the archive's {@code config.json}: the
 * NeoForm/userdev layouts are a single flat {@code patches/} tree, while
 * Forge's {@code mcp_config} ships per-side {@code client/}/{@code server/}/
 * {@code joined/} trees — only the {@code joined} one matches Allay's
 * merged decompile (regression: AL-071 — the extractor stripped only
 * {@code patches/}, so the per-side entries landed at {@code joined/net/…}
 * and {@code ApplyLoaderPatchesTask} matched zero of them).
 */
class ExtractLoaderPatchesTaskTest {

    @TempDir
    Path tempDir;

    @Test
    void mcpConfigPerSideLayoutExtractsOnlyJoinedSubtreeFlat() throws IOException {
        Map<String, String> jar = new LinkedHashMap<>();
        jar.put("config.json", """
                { "data": { "patches": {
                    "client": "patches/client/",
                    "server": "patches/server/",
                    "joined": "patches/joined/"
                } } }
                """);
        jar.put("patches/joined/net/minecraft/Foo.java.patch", "JOINED-FOO");
        jar.put("patches/joined/net/minecraft/Bar.java.patch", "JOINED-BAR");
        jar.put("patches/client/net/minecraft/client/Only.java.patch", "CLIENT-ONLY");
        jar.put("patches/server/net/minecraft/server/Only.java.patch", "SERVER-ONLY");

        Path outDir = extract(jar);

        assertTrue(Files.isRegularFile(outDir.resolve("net/minecraft/Foo.java.patch")),
                "joined patch flattened to net/...");
        assertTrue(Files.isRegularFile(outDir.resolve("net/minecraft/Bar.java.patch")),
                "joined patch flattened to net/...");
        assertFalse(Files.exists(outDir.resolve("joined")), "no leftover joined/ prefix dir");
        assertFalse(Files.exists(outDir.resolve("net/minecraft/client/Only.java.patch")),
                "client-only patch not extracted (wrong side)");
        assertFalse(Files.exists(outDir.resolve("net/minecraft/server/Only.java.patch")),
                "server-only patch not extracted (wrong side)");
    }

    @Test
    void neoformFlatDataPatchesExtractsAllFlat() throws IOException {
        Map<String, String> jar = new LinkedHashMap<>();
        jar.put("config.json", "{ \"data\": { \"patches\": \"patches/\" } }");
        jar.put("patches/net/minecraft/Foo.java.patch", "FOO");
        jar.put("patches/com/mojang/Bar.java.patch", "BAR");

        Path outDir = extract(jar);

        assertTrue(Files.isRegularFile(outDir.resolve("net/minecraft/Foo.java.patch")));
        assertTrue(Files.isRegularFile(outDir.resolve("com/mojang/Bar.java.patch")));
    }

    @Test
    void userdevTopLevelPatchesExtractsFlat() throws IOException {
        Map<String, String> jar = new LinkedHashMap<>();
        jar.put("config.json", "{ \"mcp\": \"x:y@zip\", \"patches\": \"patches/\" }");
        jar.put("patches/net/minecraft/Foo.java.patch", "FOO");

        Path outDir = extract(jar);

        assertTrue(Files.isRegularFile(outDir.resolve("net/minecraft/Foo.java.patch")));
    }

    @Test
    void missingConfigDefaultsToPatchesPrefix() throws IOException {
        Map<String, String> jar = new LinkedHashMap<>();
        jar.put("patches/net/minecraft/Foo.java.patch", "FOO");

        Path outDir = extract(jar);

        assertTrue(Files.isRegularFile(outDir.resolve("net/minecraft/Foo.java.patch")));
    }

    private Path extract(Map<String, String> jarContents) throws IOException {
        Path jar = tempDir.resolve("userdev.jar");
        writeJar(jar, jarContents);
        Path outDir = tempDir.resolve("out-" + jarContents.hashCode());

        Project project = ProjectBuilder.builder().withProjectDir(tempDir.toFile()).build();
        ExtractLoaderPatchesTask task = project.getTasks().register(
                "extractLoaderPatches", ExtractLoaderPatchesTask.class).get();
        task.getUserdevJar().set(jar.toFile());
        task.getOutputDirectory().set(outDir.toFile());
        task.extract();
        return outDir;
    }

    private static void writeJar(Path target, Map<String, String> contents) throws IOException {
        Files.createDirectories(target.getParent());
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(target))) {
            for (var entry : contents.entrySet()) {
                jos.putNextEntry(new JarEntry(entry.getKey()));
                jos.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
        }
    }
}
