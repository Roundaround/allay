package me.roundaround.allay.config;

import me.roundaround.allay.config.GameTestConfigurator.GameTestJvmArgs;
import me.roundaround.allay.config.GameTestConfigurator.ScreenshotJvmSettings;
import org.gradle.api.logging.Logging;
import org.gradle.api.provider.Provider;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AL-076: the golden-screenshot half of the {@code -Dtrove.gametest.*}
 * contract — args emitted only when a {@link ScreenshotJvmSettings} is wired,
 * {@code -PupdateGoldens} surfaced as {@code updateGoldens=true}, and the
 * end-of-run artifact/update logging tolerating every directory shape.
 */
class GameTestScreenshotArgsTest {

    @TempDir
    Path tempDir;

    private Provider<File> scanFile() throws Exception {
        Path scan = tempDir.resolve("tests.json");
        Files.writeString(scan, """
                {"clientGameTests":["com.example.GoldenTest"],"serverGameTests":[],
                 "integrationGameTests":[],"onlyGameTests":[],"disabledGameTests":[]}
                """);
        return ProjectBuilder.builder().build().getProviders().provider(scan::toFile);
    }

    @Test
    void screenshotArgsEmittedWhenSettingsPresent() throws Exception {
        ScreenshotJvmSettings settings = new ScreenshotJvmSettings(
                "/abs/loader/goldens,/abs/common/goldens", "854x480x2", 8, 0.05, false, "fabric");
        GameTestJvmArgs args = new GameTestJvmArgs(
                scanFile(), "clientGameTests", "client", "/report", "Player0", 300, "", settings);

        List<String> resolved = new ArrayList<>();
        args.asArguments().forEach(resolved::add);

        assertTrue(resolved.contains("-Dtrove.gametest.goldenDirs=/abs/loader/goldens,/abs/common/goldens"));
        assertTrue(resolved.contains("-Dtrove.gametest.loader=fabric"));
        assertTrue(resolved.contains("-Dtrove.gametest.screenshot.window=854x480x2"));
        assertTrue(resolved.contains("-Dtrove.gametest.screenshot.channelTolerance=8"));
        assertTrue(resolved.contains("-Dtrove.gametest.screenshot.maxDiffPercent=0.05"));
        assertFalse(resolved.stream().anyMatch(a -> a.contains("updateGoldens")),
                "update mode must be opt-in per run");
    }

    @Test
    void updateGoldensFlagEmitsProperty() throws Exception {
        ScreenshotJvmSettings settings = new ScreenshotJvmSettings(
                "/abs/goldens", "854x480x2", 8, 0.05, true, "neoforge");
        GameTestJvmArgs args = new GameTestJvmArgs(
                scanFile(), "clientGameTests", "client", "/report", "Player0", 300, "", settings);

        List<String> resolved = new ArrayList<>();
        args.asArguments().forEach(resolved::add);

        assertTrue(resolved.contains("-Dtrove.gametest.updateGoldens=true"));
    }

    @Test
    void noScreenshotArgsWithoutSettings() throws Exception {
        GameTestJvmArgs args = new GameTestJvmArgs(
                scanFile(), "serverGameTests", "server", "/report", "Player0", 300, "", null);

        List<String> resolved = new ArrayList<>();
        args.asArguments().forEach(resolved::add);

        assertFalse(resolved.stream().anyMatch(a -> a.contains("goldenDirs")
                || a.contains("screenshot.") || a.contains("trove.gametest.loader")));
    }

    @Test
    void goldenDirsListSplitsCsv() {
        ScreenshotJvmSettings settings = new ScreenshotJvmSettings(
                "/a,/b", "854x480x2", 8, 0.05, false, "forge");
        assertEquals(List.of("/a", "/b"), settings.goldenDirsList());
    }

    @Test
    void logScreenshotResultsToleratesAllShapes(@TempDir File reportDir) throws Exception {
        var log = Logging.getLogger(GameTestScreenshotArgsTest.class);

        // No screenshots dir at all.
        assertDoesNotThrow(() -> GameTestConfigurator.logScreenshotResults(log, reportDir));

        // Artifacts + an update manifest present.
        File shotDir = new File(reportDir, "screenshots/GoldenTest/config-screen");
        assertTrue(shotDir.mkdirs());
        Files.writeString(new File(shotDir, "actual.png").toPath(), "png");
        Files.writeString(new File(shotDir, "diff.png").toPath(), "png");
        Files.writeString(new File(reportDir, "screenshots/updated-goldens.txt").toPath(),
                "/abs/common/goldens/GoldenTest/config-screen.png\n");
        assertDoesNotThrow(() -> GameTestConfigurator.logScreenshotResults(log, reportDir));
    }
}
