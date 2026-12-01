package me.roundaround.allay.config;

import me.roundaround.allay.config.GameTestConfigurator.ScreenshotJvmSettings;
import me.roundaround.allay.config.McpBridge.McpJvmArgs;
import me.roundaround.allay.config.McpBridge.McpJvmSettings;
import org.gradle.api.provider.Provider;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpBridgeArgsTest {

    @TempDir
    Path tempDir;

    private Provider<File> scanFile(String json) throws Exception {
        Path scan = tempDir.resolve("tests.json");
        Files.writeString(scan, json);
        return ProjectBuilder.builder().build().getProviders().provider(scan::toFile);
    }

    private static List<String> resolve(McpJvmArgs args) {
        List<String> resolved = new ArrayList<>();
        args.asArguments().forEach(resolved::add);
        return resolved;
    }

    @Test
    void emitsTheBridgeContract() throws Exception {
        McpJvmArgs args = new McpJvmArgs(scanFile("""
                {"clientGameTests":["a.First","a.Second"],"serverGameTests":["a.Server"],
                 "onlyGameTests":[],"disabledGameTests":[]}
                """), new McpJvmSettings(25587, "/run/.trove-mcp", "/home/.gradle/caches/allay/mcp/token", false),
                null);

        assertEquals(List.of(
                "-Dtrove.mcp.enabled=true",
                "-Dtrove.mcp.port=25587",
                "-Dtrove.mcp.dir=/run/.trove-mcp",
                "-Dtrove.mcp.tokenFile=/home/.gradle/caches/allay/mcp/token",
                "-Dtrove.mcp.allowRemoteServers=false",
                "-Dtrove.mcp.tests=a.First,a.Second"), resolve(args));
    }

    @Test
    void testListHonoursOnlyAndDisabled() throws Exception {
        McpJvmArgs args = new McpJvmArgs(scanFile("""
                {"clientGameTests":["a.First","a.Second","a.Third"],
                 "onlyGameTests":["a.First","a.Third"],"disabledGameTests":["a.Third"]}
                """), new McpJvmSettings(0, "/d", "/t", true), null);

        List<String> resolved = resolve(args);
        assertTrue(resolved.contains("-Dtrove.mcp.tests=a.First"));
        assertTrue(resolved.contains("-Dtrove.mcp.port=0"));
        assertTrue(resolved.contains("-Dtrove.mcp.allowRemoteServers=true"));
    }

    @Test
    void neverStartsTheTestRunner() throws Exception {
        ScreenshotJvmSettings screenshots = new ScreenshotJvmSettings(
                "/g1,/g2", "854x480x2", 8, 0.05, true, "fabric");
        McpJvmArgs args = new McpJvmArgs(scanFile("{\"clientGameTests\":[\"a.First\"]}"),
                new McpJvmSettings(25587, "/d", "/t", false), screenshots);

        List<String> resolved = resolve(args);
        assertFalse(resolved.stream().anyMatch(a -> a.startsWith("-Dtrove.gametest.run")
                || a.startsWith("-Dtrove.gametest.tests")));
        assertFalse(resolved.stream().anyMatch(a -> a.contains("updateGoldens")));
        assertTrue(resolved.containsAll(List.of(
                "-Dtrove.gametest.goldenDirs=/g1,/g2",
                "-Dtrove.gametest.loader=fabric",
                "-Dtrove.gametest.screenshot.window=854x480x2",
                "-Dtrove.gametest.screenshot.channelTolerance=8",
                "-Dtrove.gametest.screenshot.maxDiffPercent=0.05")));
    }

    @Test
    void emptyScanStillArms() throws Exception {
        McpJvmArgs args = new McpJvmArgs(
                ProjectBuilder.builder().build().getProviders().provider(() -> tempDir.resolve("missing.json").toFile()),
                new McpJvmSettings(25587, "/d", "/t", false), null);

        List<String> resolved = resolve(args);
        assertTrue(resolved.contains("-Dtrove.mcp.enabled=true"));
        assertTrue(resolved.contains("-Dtrove.mcp.tests="));
    }

    @Test
    void settingsRoundTripThroughJavaSerialization() throws Exception {
        McpJvmSettings settings = new McpJvmSettings(31337, "/d", "/t", true);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(settings);
        }
        McpJvmSettings copy;
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            copy = (McpJvmSettings) in.readObject();
        }
        assertEquals(31337, copy.port());
        assertEquals("/d", copy.dir());
        assertEquals("/t", copy.tokenFile());
        assertTrue(copy.allowRemoteServers());
    }

    @Test
    void tokenFileLivesBesideAuthInTheAllayCache() {
        Path home = Path.of("gradle-home");
        assertEquals(home.resolve("caches").resolve("allay").resolve("mcp").resolve("token"),
                McpBridge.tokenFile(home));
    }
}
