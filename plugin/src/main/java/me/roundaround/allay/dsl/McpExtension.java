package me.roundaround.allay.dsl;

import org.gradle.api.provider.Property;

/**
 * Settings for trove-gametest's MCP bridge. Backs the
 * {@code allay { gametest { mcp { … } } }} sub-block; consumed by
 * {@link me.roundaround.allay.config.GameTestConfigurator}, which passes the
 * values to the bridge as {@code -Dtrove.mcp.*} system properties when a run is
 * armed with {@code -Pallay.mcp}. Without the flag these values are unused.
 *
 * <ul>
 *   <li>{@link #getPort() port} — convention {@code 25587}. The loopback port
 *       the bridge listens on; {@code 0} picks any free port.</li>
 *   <li>{@link #getAllowRemoteServers() allowRemoteServers} — convention
 *       {@code false}. Whether a connected agent may join servers other than a
 *       local one.</li>
 * </ul>
 */
public abstract class McpExtension {

    public McpExtension() {
        getPort().convention(25587);
        getAllowRemoteServers().convention(false);
    }

    public abstract Property<Integer> getPort();

    public abstract Property<Boolean> getAllowRemoteServers();

    /** DSL hoist; see {@link GameTestExtension#inheritFrom}. */
    public void inheritFrom(McpExtension parent) {
        getPort().convention(parent.getPort());
        getAllowRemoteServers().convention(parent.getAllowRemoteServers());
    }
}
