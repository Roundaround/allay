package me.roundaround.allay.install;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LaunchProfileReaderTest {

    private static final String LOADER_PROFILE = """
            {
              "id": "fabric-loader-0.20.1-26.3",
              "inheritsFrom": "26.3",
              "mainClass": "net.fabricmc.loader.impl.launch.knot.KnotClient",
              "arguments": {
                "jvm": ["-DFabricMcEmu= net.minecraft.client.main.Main "],
                "game": []
              },
              "libraries": [
                {"name": "net.fabricmc:fabric-loader:0.20.1"}
              ]
            }
            """;

    private static final String VANILLA_PROFILE = """
            {
              "id": "26.3",
              "mainClass": "net.minecraft.client.main.Main",
              "arguments": {
                "jvm": [
                  "-XX:StackShadowPages=32",
                  "-Djava.library.path=${natives_directory}/java",
                  "-cp",
                  "${classpath}"
                ],
                "game": [
                  "--username", "${auth_player_name}",
                  "--version", "${version_name}",
                  {"rules": [{"action": "allow", "features": {"is_demo_user": true}}], "value": "--demo"}
                ]
              },
              "libraries": [
                {"name": "org.lwjgl:lwjgl:3.4.3"}
              ]
            }
            """;

    @TempDir
    Path tmp;

    @Test
    void missingParentJsonTakesArgsFromVanillaProfile() throws IOException {
        Path installDir = installWithLoaderProfile();
        Path vanilla = write(tmp.resolve("cache/version.json"), VANILLA_PROFILE);

        LaunchProfile profile = LaunchProfileReader.read(installDir, "fabric-loader-0.20.1-26.3", vanilla);

        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotClient", profile.mainClass());
        assertEquals(List.of(
                "-XX:StackShadowPages=32",
                "-Djava.library.path=${natives_directory}/java",
                "-cp",
                "${classpath}",
                "-DFabricMcEmu= net.minecraft.client.main.Main "), profile.jvmArgs());
        assertEquals(List.of(
                "--username", "${auth_player_name}",
                "--version", "${version_name}"), profile.gameArgs());
        assertFalse(profile.classpath().stream().anyMatch(p -> p.toString().contains("lwjgl")),
                "vanilla libraries stay off the classpath: " + profile.classpath());
        assertTrue(profile.classpath().stream().anyMatch(p -> p.toString().contains("fabric-loader")));
    }

    @Test
    void installedParentJsonWinsOverVanillaProfile() throws IOException {
        Path installDir = installWithLoaderProfile();
        write(installDir.resolve("versions/26.3/26.3.json"), VANILLA_PROFILE);

        LaunchProfile profile = LaunchProfileReader.read(
                installDir, "fabric-loader-0.20.1-26.3", tmp.resolve("absent.json"));

        assertTrue(profile.jvmArgs().contains("-XX:StackShadowPages=32"));
        assertTrue(profile.classpath().stream().anyMatch(p -> p.toString().contains("lwjgl")),
                "installed parent's libraries are merged: " + profile.classpath());
    }

    @Test
    void vanillaJarOnlyOnClasspathWhenInstalled() throws IOException {
        Path installDir = installWithLoaderProfile();
        Path vanilla = write(tmp.resolve("cache/version.json"), VANILLA_PROFILE);
        Path vanillaJar = installDir.resolve("versions/26.3/26.3.jar");

        List<Path> without = LaunchProfileReader.read(
                installDir, "fabric-loader-0.20.1-26.3", vanilla).classpath();
        assertFalse(without.contains(vanillaJar), "absent jar left off: " + without);

        write(vanillaJar, "");
        List<Path> with = LaunchProfileReader.read(
                installDir, "fabric-loader-0.20.1-26.3", vanilla).classpath();
        assertEquals(vanillaJar, with.get(with.size() - 1));
    }

    @Test
    void vanillaProfileForOtherVersionIsRejected() throws IOException {
        Path installDir = installWithLoaderProfile();
        Path vanilla = write(tmp.resolve("cache/version.json"),
                VANILLA_PROFILE.replace("\"id\": \"26.3\"", "\"id\": \"26.1\""));

        IOException e = assertThrows(IOException.class,
                () -> LaunchProfileReader.read(installDir, "fabric-loader-0.20.1-26.3", vanilla));
        assertTrue(e.getMessage().contains("inherits from 26.3"), e.getMessage());
    }

    private Path installWithLoaderProfile() throws IOException {
        Path installDir = tmp.resolve("install");
        write(installDir.resolve("versions/fabric-loader-0.20.1-26.3/fabric-loader-0.20.1-26.3.json"),
                LOADER_PROFILE);
        return installDir;
    }

    private static Path write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }
}
