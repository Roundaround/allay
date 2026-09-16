package me.roundaround.allay.game;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class GameJarTest {
    @TempDir
    Path tmp;

    @Test
    void swapsEveryMinecraftJarForTheLinemappedJarAndCollapsesDuplicates() throws IOException {
        File loader = new File(tmp.toFile(), "forge-universal.jar");
        File client = new File(tmp.toFile(), "forge-client.jar");
        File vanilla = new File(tmp.toFile(), "26.2.jar");
        File linemapped = Files.createFile(tmp.resolve("joined-vanilla-linemapped.jar")).toFile();

        List<File> ide = GameJar.withLinemappedMinecraft(
                List.of(loader, client, vanilla), Set.of(client, vanilla), linemapped);

        assertEquals(List.of(loader, linemapped), ide);
    }

    @Test
    void prefersTheLinemappedJarOnceItExists() throws IOException {
        Project project = ProjectBuilder.builder().withProjectDir(tmp.toFile()).build();
        File plain = Files.createFile(tmp.resolve("joined.jar")).toFile();
        File linemapped = new File(tmp.toFile(), "joined-linemapped.jar");

        assertEquals(plain, GameJar.preferLinemapped(project.getProviders(), plain, linemapped).get());
        Files.createFile(linemapped.toPath());
        assertEquals(linemapped, GameJar.preferLinemapped(project.getProviders(), plain, linemapped).get());
    }

    @Test
    void leavesTheClasspathAloneUntilTheLinemappedJarExists() {
        File vanilla = new File(tmp.toFile(), "26.2.jar");
        List<File> classpath = List.of(vanilla);

        List<File> ide = GameJar.withLinemappedMinecraft(
                classpath, Set.of(vanilla), new File(tmp.toFile(), "missing.jar"));

        assertSame(classpath, ide);
    }
}
