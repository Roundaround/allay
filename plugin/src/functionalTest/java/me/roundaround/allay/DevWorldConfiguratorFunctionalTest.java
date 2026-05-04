package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies SPEC §5.11: prepareDevWorld registers under the Allay group,
 * has the conventional defaults wired, and end-to-end produces options.txt
 * + eula.txt at {@code {projectDir}/run/} with the right contents.
 */
class DevWorldConfiguratorFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void prepareDevWorldRegisteredUnderAllayGroup() throws IOException {
        writeBuild("");
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("prepareDevWorld"),
                "prepareDevWorld registered in the Allay task group: " + out);
    }

    @Test
    void runningProducesBothFilesInDefaultRunDir() throws IOException {
        writeBuild("");
        run("prepareDevWorld");

        File runDir = new File(projectDir, "run");
        File options = new File(runDir, "options.txt");
        File eula = new File(runDir, "eula.txt");

        assertTrue(options.exists(),
                "options.txt produced at default {projectDir}/run/: " + options);
        assertTrue(eula.exists(),
                "eula.txt produced at default {projectDir}/run/: " + eula);

        String optionsContent = Files.readString(options.toPath());
        assertTrue(optionsContent.contains("overrideWidth:1920"),
                "Default width 1920: " + optionsContent);
        assertTrue(optionsContent.contains("overrideHeight:1080"),
                "Default height 1080: " + optionsContent);
        assertTrue(optionsContent.contains("soundCategory_master:0.69"),
                "Default master 0.69: " + optionsContent);
        assertTrue(optionsContent.contains("soundCategory_music:0.0"),
                "Default music 0.0: " + optionsContent);

        String eulaContent = Files.readString(eula.toPath());
        assertTrue(eulaContent.contains("eula=true"),
                "eula=true present: " + eulaContent);
    }

    @Test
    void consumerCanCustomizeViaTasksDotNamed() throws IOException {
        writeBuild("""
                import me.roundaround.allay.devworld.PrepareDevWorldTask

                tasks.named<PrepareDevWorldTask>("prepareDevWorld") {
                    optionsTxtWidth.set(2560)
                    optionsTxtHeight.set(1440)
                    initializeEulaTxt.set(false)
                }
                """);
        run("prepareDevWorld");

        File runDir = new File(projectDir, "run");
        String optionsContent = Files.readString(new File(runDir, "options.txt").toPath());
        assertTrue(optionsContent.contains("overrideWidth:2560"),
                "Consumer-overridden width: " + optionsContent);
        assertTrue(optionsContent.contains("overrideHeight:1440"),
                "Consumer-overridden height: " + optionsContent);
        assertTrue(!new File(runDir, "eula.txt").exists(),
                "eula.txt skipped per initializeEulaTxt=false");
    }

    @Test
    void consumerCanRetargetWorkingDirectory() throws IOException {
        writeBuild("""
                import me.roundaround.allay.devworld.PrepareDevWorldTask

                tasks.named<PrepareDevWorldTask>("prepareDevWorld") {
                    workingDirectory.set(layout.projectDirectory.dir("custom-run"))
                }
                """);
        run("prepareDevWorld");

        File customDir = new File(projectDir, "custom-run");
        assertTrue(new File(customDir, "options.txt").exists(),
                "options.txt landed in the consumer-specified custom-run dir");
        assertTrue(new File(customDir, "eula.txt").exists(),
                "eula.txt landed in the consumer-specified custom-run dir");
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private void writeBuild(String extraScript) throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-devworld-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                """ + extraScript);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
