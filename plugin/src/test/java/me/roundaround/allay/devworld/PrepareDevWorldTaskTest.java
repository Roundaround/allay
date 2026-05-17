package me.roundaround.allay.devworld;

import org.gradle.api.Project;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrepareDevWorldTaskTest {

    @TempDir
    File tempDir;

    private PrepareDevWorldTask task;

    @BeforeEach
    void setUp() {
        Project project = ProjectBuilder.builder().build();
        TaskProvider<PrepareDevWorldTask> provider =
                project.getTasks().register("prepareDevWorld", PrepareDevWorldTask.class);
        task = provider.get();
        assertNotNull(task);

        // Wire the same conventions DevWorldConfigurator wires in production —
        // these tests verify task action behavior, not the configurator wiring.
        task.getWorkingDirectory().set(tempDir);
        task.getInitializeOptionsTxt().convention(true);
        task.getOverwriteOptionsTxt().convention(true);
        task.getOptionsTxtWidth().convention(1920);
        task.getOptionsTxtHeight().convention(1080);
        task.getOptionsTxtSoundMaster().convention(0.69);
        task.getOptionsTxtSoundMusic().convention(0.0);
        task.getOptionsTxtNarrator().convention(0);
        task.getInitializeEulaTxt().convention(true);
    }

    @Test
    void writesBothFilesByDefault() throws IOException {
        task.prepare();

        assertTrue(new File(tempDir, "options.txt").exists(),
                "options.txt written");
        assertTrue(new File(tempDir, "eula.txt").exists(),
                "eula.txt written");
    }

    @Test
    void initializeOptionsTxtFalseSkipsOptionsTxt() throws IOException {
        task.getInitializeOptionsTxt().set(false);
        task.prepare();

        assertFalse(new File(tempDir, "options.txt").exists(),
                "options.txt not written when initializeOptionsTxt=false");
        assertTrue(new File(tempDir, "eula.txt").exists(),
                "eula.txt still written (independent toggle)");
    }

    @Test
    void initializeEulaTxtFalseSkipsEulaTxt() throws IOException {
        task.getInitializeEulaTxt().set(false);
        task.prepare();

        assertTrue(new File(tempDir, "options.txt").exists(),
                "options.txt still written");
        assertFalse(new File(tempDir, "eula.txt").exists(),
                "eula.txt not written when initializeEulaTxt=false");
    }

    @Test
    void overwriteOptionsTxtFalseLeavesExistingFileAlone() throws IOException {
        File optionsFile = new File(tempDir, "options.txt");
        Files.writeString(optionsFile.toPath(), "overrideWidth:800\nlang:fr_fr\n");
        task.getOverwriteOptionsTxt().set(false);

        task.prepare();

        // File preserved verbatim — Allay didn't touch it.
        String content = Files.readString(optionsFile.toPath());
        assertEquals("overrideWidth:800\nlang:fr_fr\n", content,
                "Existing file unchanged when overwriteOptionsTxt=false");
    }

    @Test
    void overwriteOptionsTxtTrueRewritesKnownKeysInExistingFile() throws IOException {
        File optionsFile = new File(tempDir, "options.txt");
        Files.writeString(optionsFile.toPath(), "overrideWidth:800\nlang:fr_fr\n");

        task.prepare();

        String content = Files.readString(optionsFile.toPath());
        assertTrue(content.contains("overrideWidth:1920"),
                "Known key rewritten: " + content);
        assertTrue(content.contains("lang:fr_fr"),
                "Unknown key preserved: " + content);
    }

    @Test
    void honorsCustomConfiguredValues() throws IOException {
        task.getOptionsTxtWidth().set(2560);
        task.getOptionsTxtHeight().set(1440);
        task.getOptionsTxtSoundMaster().set(0.5);
        task.getOptionsTxtSoundMusic().set(0.25);
        task.getOptionsTxtNarrator().set(3);

        task.prepare();

        String content = Files.readString(new File(tempDir, "options.txt").toPath());
        assertTrue(content.contains("overrideWidth:2560"), "Custom width: " + content);
        assertTrue(content.contains("overrideHeight:1440"), "Custom height: " + content);
        assertTrue(content.contains("soundCategory_master:0.5"), "Custom master: " + content);
        assertTrue(content.contains("soundCategory_music:0.25"), "Custom music: " + content);
        assertTrue(content.contains("narrator:3"), "Custom narrator: " + content);
    }

    @Test
    void defaultNarratorIsOff() throws IOException {
        task.prepare();
        String content = Files.readString(new File(tempDir, "options.txt").toPath());
        assertTrue(content.contains("narrator:0"),
                "narrator defaults to 0 (Off) so a stray F11 doesn't trigger the voice: "
                        + content);
    }

    @Test
    void eulaIsParseableAsJavaProperties() throws IOException {
        task.prepare();

        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(new File(tempDir, "eula.txt").toPath())) {
            props.load(in);
        }
        assertEquals("true", props.getProperty("eula"));
    }

    @Test
    void createsWorkingDirIfMissing() throws IOException {
        File nestedDir = new File(tempDir, "nested/run");
        task.getWorkingDirectory().set(nestedDir);

        task.prepare();

        assertTrue(nestedDir.isDirectory(), "Working dir created");
        assertTrue(new File(nestedDir, "options.txt").exists());
        assertTrue(new File(nestedDir, "eula.txt").exists());
    }
}
