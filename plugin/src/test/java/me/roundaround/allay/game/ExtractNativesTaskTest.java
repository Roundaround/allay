package me.roundaround.allay.game;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtractNativesTaskTest {

    @TempDir
    File tempDir;

    @Test
    void extractsContentSkippingMetaInf() throws Exception {
        Path libsDir = tempDir.toPath().resolve("libraries");
        Path nativeJar = libsDir.resolve("com/example/native/1.0/native-1.0-natives-linux.jar");
        Files.createDirectories(nativeJar.getParent());
        writeJar(nativeJar, entry("liblwjgl.so", "fake-binary".getBytes(StandardCharsets.UTF_8)),
                entry("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8)),
                entry("META-INF/services/foo", "service".getBytes(StandardCharsets.UTF_8)),
                entry("native-image/info.txt", "extra".getBytes(StandardCharsets.UTF_8)));

        Path listFile = tempDir.toPath().resolve("natives-list.txt");
        Files.writeString(listFile, "com/example/native/1.0/native-1.0-natives-linux.jar");

        Path nativesDir = tempDir.toPath().resolve("natives");

        ExtractNativesTask task = newTask();
        task.getNativeJarsListFile().set(listFile.toFile());
        task.getLibrariesDirectory().set(libsDir.toFile());
        task.getNativesDirectory().set(nativesDir.toFile());

        task.extract();

        Path extractedSo = nativesDir.resolve("liblwjgl.so");
        assertTrue(Files.exists(extractedSo), "Native binary extracted");
        assertArrayEquals("fake-binary".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(extractedSo));

        assertTrue(Files.exists(nativesDir.resolve("native-image/info.txt")),
                "Non-META-INF nested files extracted");
        assertFalse(Files.exists(nativesDir.resolve("META-INF/MANIFEST.MF")),
                "META-INF entries skipped");
        assertFalse(Files.exists(nativesDir.resolve("META-INF/services/foo")),
                "META-INF/services entries skipped");
    }

    @Test
    void emptyListProducesEmptyNativesDir() throws Exception {
        Path listFile = tempDir.toPath().resolve("natives-list.txt");
        Files.writeString(listFile, "");

        Path nativesDir = tempDir.toPath().resolve("natives");
        Path libsDir = tempDir.toPath().resolve("libraries");
        Files.createDirectories(libsDir);

        ExtractNativesTask task = newTask();
        task.getNativeJarsListFile().set(listFile.toFile());
        task.getLibrariesDirectory().set(libsDir.toFile());
        task.getNativesDirectory().set(nativesDir.toFile());

        task.extract();

        assertTrue(Files.exists(nativesDir));
        try (var stream = Files.list(nativesDir)) {
            assertTrue(stream.findAny().isEmpty(), "natives dir is empty");
        }
    }

    private ExtractNativesTask newTask() {
        Project project = ProjectBuilder.builder().build();
        return project.getTasks().register("extractNatives", ExtractNativesTask.class).get();
    }

    private record JarEntry(String name, byte[] content) {
    }

    private static JarEntry entry(String name, byte[] content) {
        return new JarEntry(name, content);
    }

    private static void writeJar(Path target, JarEntry... entries) throws IOException {
        try (OutputStream out = Files.newOutputStream(target);
             ZipOutputStream zos = new ZipOutputStream(out)) {
            for (JarEntry e : entries) {
                ZipEntry ze = new ZipEntry(e.name());
                zos.putNextEntry(ze);
                zos.write(e.content());
                zos.closeEntry();
            }
        }
    }
}
