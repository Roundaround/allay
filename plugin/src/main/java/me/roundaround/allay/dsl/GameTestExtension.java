package me.roundaround.allay.dsl;

import org.gradle.api.Action;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Property;

import javax.inject.Inject;

/**
 * Toggles for the game-test feature. Backs the {@code allay { gametest { … } }}
 * sub-block; the {@code runClientGameTests} / {@code runServerGameTests} tasks that
 * {@link me.roundaround.allay.config.RunConfigConfigurator} registers and
 * {@link me.roundaround.allay.config.GameTestConfigurator} wires drive
 * trove-gametest against every {@code @ClientGameTest} / {@code @ServerGameTest}
 * class the build-time scan discovered.
 *
 * <p>Field set echoes Fabric Loom's {@code GameTestSettings} (the closest
 * existing analog): a master toggle, per-side enables, a source-set switch, an
 * EULA acknowledgement, the test username, and a per-test timeout.
 *
 * <p>Selecting <em>which</em> tests a run executes is deliberately NOT a DSL
 * field — it is per-run, not per-build. Mark a test class
 * {@code me.roundaround.allay.api.gametest.Only} / {@code Disabled} in source, or
 * pass {@code -Pallay.gametest.tests=<patterns>} on the command line; see
 * {@code GameTestConfigurator#selectTests}.
 *
 * <p>Managed-type pattern: every field is an abstract {@code Property} getter
 * with a convention set in the constructor, the same shape
 * {@link DatagenExtension} uses (no-arg constructor → Gradle's class generator
 * auto-implements the abstract getters).
 *
 * <ul>
 *   <li>{@link #getEnabled() enabled} — convention {@code true}. When false,
 *       {@code GameTestConfigurator} disables BOTH test tasks.</li>
 *   <li>{@link #getEnableClientTests() enableClientTests} — convention
 *       {@code true}. Gates {@code runClientGameTests} (the real-window e2e path).</li>
 *   <li>{@link #getEnableServerTests() enableServerTests} — convention
 *       {@code true}. Gates {@code runServerGameTests} (the headless server path).</li>
 *   <li>{@link #getCreateSourceSet() createSourceSet} — convention {@code true}.
 *       When set, Allay adds a {@code gametest} source set (and a
 *       {@code gametestImplementation} configuration extending the main runtime)
 *       holding the test classes, kept out of the shipped jar.</li>
 *   <li>{@link #getEula() eula} — convention {@code false}. Acknowledges the
 *       Minecraft EULA for the throwaway test worlds the client path creates;
 *       the launcher refuses to run client tests until it is {@code true}.</li>
 *   <li>{@link #getUsername() username} — convention {@code "Player0"}. The
 *       offline username the test client launches with.</li>
 *   <li>{@link #getTimeoutSeconds() timeoutSeconds} — convention {@code 300}.
 *       Per-test wall-clock budget trove-gametest enforces before failing a
 *       hung test.</li>
 * </ul>
 */
public abstract class GameTestExtension {

    private final ScreenshotsExtension screenshots;
    private final McpExtension mcp;

    @Inject
    public GameTestExtension(ObjectFactory objects) {
        this.screenshots = objects.newInstance(ScreenshotsExtension.class);
        this.mcp = objects.newInstance(McpExtension.class);

        getEnabled().convention(true);
        getEnableClientTests().convention(true);
        getEnableServerTests().convention(true);
        getCreateSourceSet().convention(true);
        getEula().convention(false);
        getUsername().convention("Player0");
        getTimeoutSeconds().convention(300);
        getGlobalTimeoutSeconds().convention(1200);
    }

    public abstract Property<Boolean> getEnabled();

    public abstract Property<Boolean> getEnableClientTests();

    public abstract Property<Boolean> getEnableServerTests();

    public abstract Property<Boolean> getCreateSourceSet();

    public abstract Property<Boolean> getEula();

    public abstract Property<String> getUsername();

    public abstract Property<Integer> getTimeoutSeconds();

    /**
     * Wall-clock backstop for a whole test run (convention {@code 1200} = 20 min),
     * applied as the run task's {@code timeout}. If the launched client/server JVM
     * hasn't exited by then it is killed and the build fails — so a wedged run (e.g.
     * the harness never armed, or a test hangs past {@link #getTimeoutSeconds()})
     * never leaves a server idling forever. Generous by default so it never
     * false-positives a large suite; lower it for tighter CI.
     */
    public abstract Property<Integer> getGlobalTimeoutSeconds();

    /** Screenshot-golden settings; see {@link ScreenshotsExtension}. */
    public ScreenshotsExtension getScreenshots() {
        return this.screenshots;
    }

    /** DSL entry point for {@code gametest { screenshots { … } }}. */
    public void screenshots(Action<? super ScreenshotsExtension> action) {
        action.execute(this.screenshots);
    }

    /** MCP-bridge settings for {@code -Pallay.mcp} runs; see {@link McpExtension}. */
    public McpExtension getMcp() {
        return this.mcp;
    }

    /** DSL entry point for {@code gametest { mcp { … } }}. */
    public void mcp(Action<? super McpExtension> action) {
        action.execute(this.mcp);
    }

    /**
     * DSL hoist. Wires this extension's managed Properties to default to
     * {@code parent}'s via {@link Property#convention} so a per-loader
     * subproject under an umbrella inherits the umbrella's
     * {@code gametest { … }} declaration without re-stating it. Each
     * subproject can still override any field with {@code .set(...)}.
     */
    public void inheritFrom(GameTestExtension parent) {
        getEnabled().convention(parent.getEnabled());
        getEnableClientTests().convention(parent.getEnableClientTests());
        getEnableServerTests().convention(parent.getEnableServerTests());
        getCreateSourceSet().convention(parent.getCreateSourceSet());
        getEula().convention(parent.getEula());
        getUsername().convention(parent.getUsername());
        getTimeoutSeconds().convention(parent.getTimeoutSeconds());
        getGlobalTimeoutSeconds().convention(parent.getGlobalTimeoutSeconds());
        this.screenshots.inheritFrom(parent.getScreenshots());
        this.mcp.inheritFrom(parent.getMcp());
    }
}
