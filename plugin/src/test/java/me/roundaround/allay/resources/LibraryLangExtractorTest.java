package me.roundaround.allay.resources;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LibraryLangExtractorTest {

    @TempDir
    Path tempDir;

    @Test
    void extractsLangFilesFromJarUnderNamespace() throws IOException {
        File jar = tempDir.resolve("samplelib-core-1.0.0+26.1.jar").toFile();
        writeJar(jar, Map.of(
                "assets/samplelib/lang/en_us.json", "{\"core.title\": \"Core\"}",
                "assets/samplelib/lang/fr_fr.json", "{\"core.title\": \"Coeur\"}",
                // Decoy: outside the namespace — must be ignored.
                "assets/other/lang/en_us.json", "{\"other.title\": \"Skip\"}",
                // Decoy: not a JSON — must be ignored.
                "assets/samplelib/lang/notes.txt", "should not appear"
        ));

        Path stagingDir = tempDir.resolve("staging");
        List<Path> extracted = LibraryLangExtractor.extract(List.of(jar), "samplelib", stagingDir);

        List<String> filenames = extracted.stream()
                .map(p -> p.getFileName().toString())
                .sorted()
                .collect(Collectors.toList());
        assertEquals(List.of("en_us.json", "fr_fr.json"), filenames,
                "Only .json files under the matching namespace are extracted");

        // Per-JAR subdirectory layout: stagingDir/{jarBaseName}/{filename}
        Path enUs = stagingDir.resolve("samplelib-core-1.0.0+26.1").resolve("en_us.json");
        assertTrue(Files.exists(enUs), "Per-JAR subdir layout: " + enUs);
        assertEquals("{\"core.title\": \"Core\"}", Files.readString(enUs).trim());
    }

    @Test
    void multipleJarsWithSameFilenameStayedSeparateOnDisk() throws IOException {
        File coreJar = tempDir.resolve("samplelib-core.jar").toFile();
        File guiJar = tempDir.resolve("samplelib-gui.jar").toFile();
        writeJar(coreJar, Map.of("assets/samplelib/lang/en_us.json", "{\"a\": \"1\"}"));
        writeJar(guiJar, Map.of("assets/samplelib/lang/en_us.json", "{\"b\": \"2\"}"));

        Path stagingDir = tempDir.resolve("staging");
        List<Path> extracted = LibraryLangExtractor.extract(List.of(coreJar, guiJar), "samplelib", stagingDir);

        assertEquals(2, extracted.size(),
                "Both en_us.json files extracted into per-JAR subdirs without colliding");
        assertTrue(Files.exists(stagingDir.resolve("samplelib-core").resolve("en_us.json")));
        assertTrue(Files.exists(stagingDir.resolve("samplelib-gui").resolve("en_us.json")));
    }

    @Test
    void jarWithoutMatchingNamespaceProducesNothing() throws IOException {
        File jar = tempDir.resolve("foo.jar").toFile();
        writeJar(jar, Map.of("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n\n"));

        Path stagingDir = tempDir.resolve("staging");
        List<Path> extracted = LibraryLangExtractor.extract(List.of(jar), "samplelib", stagingDir);

        assertTrue(extracted.isEmpty(),
                "JAR without assets/{namespace}/lang/ contributes no entries");
    }

    @Test
    void nonExistentJarsAreSkippedSilently() throws IOException {
        File realJar = tempDir.resolve("real.jar").toFile();
        File missing = tempDir.resolve("missing.jar").toFile();
        writeJar(realJar, Map.of("assets/samplelib/lang/en_us.json", "{}"));

        Path stagingDir = tempDir.resolve("staging");
        List<Path> extracted = LibraryLangExtractor.extract(
                List.of(missing, realJar), "samplelib", stagingDir);

        assertEquals(1, extracted.size(),
                "Missing JAR skipped; real one still extracted");
    }

    @Test
    void deleteRecursivelyHandlesNestedDirectoriesAndIsIdempotent() throws IOException {
        Path root = tempDir.resolve("toDelete");
        Files.createDirectories(root.resolve("a/b/c"));
        Files.writeString(root.resolve("a/file.txt"), "x");
        Files.writeString(root.resolve("a/b/c/deep.txt"), "y");

        LibraryLangExtractor.deleteRecursively(root);
        assertFalse(Files.exists(root), "Recursive delete removed every entry");

        // Idempotent on missing root.
        LibraryLangExtractor.deleteRecursively(root);
    }

    private static void writeJar(File target, Map<String, String> entries) throws IOException {
        try (OutputStream os = Files.newOutputStream(target.toPath());
             JarOutputStream jos = new JarOutputStream(os)) {
            for (var e : entries.entrySet()) {
                jos.putNextEntry(new JarEntry(e.getKey()));
                jos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
        }
    }
}
