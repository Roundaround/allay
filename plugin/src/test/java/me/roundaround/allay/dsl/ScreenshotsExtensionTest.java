package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScreenshotsExtensionTest {

    private final Project project = ProjectBuilder.builder().build();

    private GameTestExtension newGameTest() {
        return project.getObjects().newInstance(GameTestExtension.class);
    }

    @Test
    void screenshotDefaultsMatchDesign() {
        ScreenshotsExtension screenshots = newGameTest().getScreenshots();

        assertTrue(screenshots.getEnabled().get());
        assertEquals(854, screenshots.getWindowWidth().get());
        assertEquals(480, screenshots.getWindowHeight().get());
        assertEquals(2, screenshots.getGuiScale().get());
        assertEquals(8, screenshots.getChannelTolerance().get());
        assertEquals(0.05, screenshots.getMaxDiffPercent().get());
        assertFalse(screenshots.getGoldensDir().isPresent());
    }

    @Test
    void nestedDslActionConfiguresTheSameInstance() {
        GameTestExtension gametest = newGameTest();
        gametest.screenshots(s -> s.getChannelTolerance().set(20));

        assertEquals(20, gametest.getScreenshots().getChannelTolerance().get());
    }

    @Test
    void inheritFromPropagatesScreenshotSettings() {
        GameTestExtension parent = newGameTest();
        GameTestExtension child = newGameTest();
        parent.getScreenshots().getWindowWidth().set(1920);
        parent.getScreenshots().getWindowHeight().set(1080);
        parent.getScreenshots().getMaxDiffPercent().set(0.2);

        child.inheritFrom(parent);

        assertEquals(1920, child.getScreenshots().getWindowWidth().get());
        assertEquals(1080, child.getScreenshots().getWindowHeight().get());
        assertEquals(0.2, child.getScreenshots().getMaxDiffPercent().get());

        // A child override still wins over the inherited convention.
        child.getScreenshots().getWindowWidth().set(854);
        assertEquals(854, child.getScreenshots().getWindowWidth().get());
    }
}
