package me.roundaround.allay.devworld;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EulaTxtWriterTest {

    @TempDir
    Path tempDir;

    @Test
    void writesEulaTrueAsAJavaPropertiesFile() throws IOException {
        Path target = tempDir.resolve("eula.txt");
        EulaTxtWriter.write(target);

        assertTrue(Files.exists(target));

        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(target)) {
            props.load(in);
        }
        assertEquals("true", props.getProperty("eula"),
                "eula=true present and parseable as a Properties file");
    }

    @Test
    void includesAllayProvenanceInHeaderComment() throws IOException {
        Path target = tempDir.resolve("eula.txt");
        EulaTxtWriter.write(target);

        String content = Files.readString(target);
        assertTrue(content.contains("Allay Gradle plugin"),
                "Header mentions the plugin: " + content);
        assertTrue(content.contains("https://aka.ms/MinecraftEULA"),
                "Header points at Microsoft's EULA URL: " + content);
    }

    @Test
    void overwritesExistingFile() throws IOException {
        Path target = tempDir.resolve("eula.txt");
        Files.writeString(target, "eula=false\n");

        EulaTxtWriter.write(target);

        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(target)) {
            props.load(in);
        }
        assertEquals("true", props.getProperty("eula"),
                "Existing eula=false replaced with eula=true");
    }

    @Test
    void createsParentDirectoriesIfMissing() throws IOException {
        Path target = tempDir.resolve("a/b/c/eula.txt");
        EulaTxtWriter.write(target);
        assertTrue(Files.exists(target),
                "Nested parent dirs created automatically");
    }
}
