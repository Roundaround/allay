package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.gamepatch.PatchGameJarForInjectionTask;
import org.gradle.api.Project;
import org.gradle.plugins.ide.idea.model.IdeaModel;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AL-074: on a cold checkout the synthetic {@code allay.minecraft:patched-client}
 * repo has a POM but no jar, and configuration-cache store resolves
 * compileClasspath before any task runs — so the first build failed with
 * "Could not find patched-client-{mc}.jar". The configurator now seeds a
 * placeholder jar eagerly (like the POM) that the patch task overwrites.
 */
class GameSourceAttachConfiguratorTest {

    @TempDir
    File projectDir;

    @Test
    void coldProjectGetsPlaceholderJarNextToPom() throws Exception {
        Project project = projectWithMinecraftVersion("26.1");

        new GameSourceAttachConfigurator(AllayProperties.read(project)).apply(project);

        File artifactDir = new File(projectDir,
                ".gradle/allay/game/repo/allay/minecraft/patched-client/26.1");
        assertTrue(new File(artifactDir, "patched-client-26.1.pom").isFile());

        File jar = new File(artifactDir, "patched-client-26.1.jar");
        assertTrue(jar.isFile(), "placeholder jar must exist so cc-store can resolve compileClasspath");
        try (JarFile jarFile = new JarFile(jar)) {
            assertNotNull(jarFile.getManifest(), "placeholder must be a readable jar");
            assertEquals("true", jarFile.getManifest().getMainAttributes().getValue("Allay-Placeholder"));
        }
    }

    @Test
    void existingPatchedJarIsNotClobbered() throws Exception {
        Project project = projectWithMinecraftVersion("26.1");
        File jar = new File(projectDir,
                ".gradle/allay/game/repo/allay/minecraft/patched-client/26.1/patched-client-26.1.jar");
        assertTrue(jar.getParentFile().mkdirs());
        Files.writeString(jar.toPath(), "real patched jar bytes");

        new GameSourceAttachConfigurator(AllayProperties.read(project)).apply(project);

        assertEquals("real patched jar bytes", Files.readString(jar.toPath()),
                "an already-produced patched jar must never be replaced by a placeholder");
    }

    @Test
    void asksIntellijToDownloadSources() throws Exception {
        Project project = projectWithMinecraftVersion("26.1");
        new GameSourceAttachConfigurator(AllayProperties.read(project)).apply(project);
        IdeaModel idea = project.getExtensions().getByType(IdeaModel.class);
        assertTrue(idea.getModule().isDownloadSources(),
                "IntelliJ only attaches the repo's -sources.jar when the module opts in (what Loom did)");
    }

    private Project projectWithMinecraftVersion(String minecraftVersion) throws Exception {
        Files.writeString(new File(projectDir, "gradle.properties").toPath(),
                "minecraft_version=" + minecraftVersion);
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build();
        project.getPluginManager().apply("java-library");
        project.getTasks().register("patchGameJarForInjection", PatchGameJarForInjectionTask.class);
        return project;
    }
}
