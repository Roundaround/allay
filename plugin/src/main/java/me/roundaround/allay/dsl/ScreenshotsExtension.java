package me.roundaround.allay.dsl;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;

/**
 * Screenshot-golden settings for the game-test runs. Backs the
 * {@code allay { gametest { screenshots { … } } }} sub-block; consumed by
 * {@link me.roundaround.allay.config.GameTestConfigurator}, which passes the
 * values to trove-gametest as {@code -Dtrove.gametest.*} system properties.
 * The runtime half ({@code assertScreenshot} + golden compare) lives in
 * trove-gametest; without it these args are inert.
 *
 * <ul>
 *   <li>{@link #getEnabled() enabled} — convention {@code true}. When false,
 *       no golden/screenshot args are passed and {@code assertScreenshot}
 *       fails at runtime with "golden dirs not configured".</li>
 *   <li>{@link #getWindowWidth() windowWidth} / {@link #getWindowHeight()
 *       windowHeight} / {@link #getGuiScale() guiScale} — convention
 *       {@code 854×480 @ 2}: the capture environment
 *       {@code stabilizeForScreenshots} pins before the first golden
 *       assertion. The golden's dimensions are part of its identity, so
 *       changing these invalidates existing goldens.</li>
 *   <li>{@link #getChannelTolerance() channelTolerance} — convention
 *       {@code 8}: default per-channel 0–255 slack, overridable per spec.</li>
 *   <li>{@link #getMaxDiffPercent() maxDiffPercent} — convention
 *       {@code 0.05}: default % of compared pixels allowed to differ.</li>
 *   <li>{@link #getGoldensDir() goldensDir} — optional override for the
 *       golden storage root. Default is by convention:
 *       {@code src/gametest/resources/goldens} in the loader project first,
 *       then the shared common tree.</li>
 * </ul>
 */
public abstract class ScreenshotsExtension {

    public ScreenshotsExtension() {
        getEnabled().convention(true);
        getWindowWidth().convention(854);
        getWindowHeight().convention(480);
        getGuiScale().convention(2);
        getChannelTolerance().convention(8);
        getMaxDiffPercent().convention(0.05);
    }

    public abstract Property<Boolean> getEnabled();

    public abstract Property<Integer> getWindowWidth();

    public abstract Property<Integer> getWindowHeight();

    public abstract Property<Integer> getGuiScale();

    public abstract Property<Integer> getChannelTolerance();

    public abstract Property<Double> getMaxDiffPercent();

    public abstract DirectoryProperty getGoldensDir();

    /** DSL hoist; see {@link GameTestExtension#inheritFrom}. */
    public void inheritFrom(ScreenshotsExtension parent) {
        getEnabled().convention(parent.getEnabled());
        getWindowWidth().convention(parent.getWindowWidth());
        getWindowHeight().convention(parent.getWindowHeight());
        getGuiScale().convention(parent.getGuiScale());
        getChannelTolerance().convention(parent.getChannelTolerance());
        getMaxDiffPercent().convention(parent.getMaxDiffPercent());
        getGoldensDir().convention(parent.getGoldensDir());
    }
}
