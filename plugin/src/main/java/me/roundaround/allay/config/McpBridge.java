package me.roundaround.allay.config;

import me.roundaround.allay.config.GameTestConfigurator.ScreenshotJvmSettings;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.GameTestExtension;
import org.gradle.api.Project;
import org.gradle.api.provider.Provider;
import org.gradle.process.CommandLineArgumentProvider;

import java.io.File;
import java.io.Serializable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * {@code -Pallay.mcp}: arms the MCP bridge inside trove-gametest's harness for
 * dev client runs. {@link GameTestConfigurator} stages the relocated
 * {@code gametestShadowJar} into {@code run/mods/} for the armed runs and adds
 * {@link McpJvmArgs}; {@link RunConfigConfigurator} skips its plain-run unstage
 * of that jar on the same runs. Both ask {@link #armsPlainRun} so they agree.
 * The bridge is inert without {@code -Dtrove.mcp.enabled=true}, so an unarmed
 * build is unchanged.
 */
final class McpBridge {

    static final String PROPERTY = "allay.mcp";

    /** Plain runs the flag arms. The NoMod variants never do: no consumer jar for the harness to bind to. */
    static final Set<String> ARMED_PLAIN_RUNS = Set.of("runClient", "runClientAuthenticated");

    static final String AUTHENTICATED_RUN = "runClientAuthenticated";

    private McpBridge() {
    }

    /** {@code -Pallay.mcp} is present and not {@code false}. */
    static boolean requested(Project project) {
        return project.getProviders().gradleProperty(PROPERTY)
                .map(value -> !"false".equalsIgnoreCase(value.trim()))
                .getOrElse(false);
    }

    /** Requested, on a consumer whose game-test pipeline is on. Reads the DSL, so only after evaluation. */
    static boolean arms(Project project) {
        if (!requested(project)) {
            return false;
        }
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);
        GameTestExtension gametest = extension.getGametest();
        return !extension.isLibraryMode()
                && gametest.getEnabled().get()
                && gametest.getCreateSourceSet().get();
    }

    static boolean armsPlainRun(Project project, String taskName) {
        return ARMED_PLAIN_RUNS.contains(taskName) && arms(project);
    }

    /** The bridge's bearer token, beside {@code auth/} in the per-user Allay cache; the bridge creates it. */
    static Path tokenFile(Path gradleUserHome) {
        return gradleUserHome.resolve("caches/allay/mcp/token");
    }

    /**
     * CC-safe carrier for one armed run's {@code -Dtrove.mcp.*} values. Plain
     * serializable class, not a record — see {@link ScreenshotJvmSettings}.
     */
    static final class McpJvmSettings implements Serializable {
        private final int port;
        private final String dir;
        private final String tokenFile;
        private final boolean allowRemoteServers;

        McpJvmSettings(int port, String dir, String tokenFile, boolean allowRemoteServers) {
            this.port = port;
            this.dir = dir;
            this.tokenFile = tokenFile;
            this.allowRemoteServers = allowRemoteServers;
        }

        int port() {
            return port;
        }

        String dir() {
            return dir;
        }

        String tokenFile() {
            return tokenFile;
        }

        boolean allowRemoteServers() {
            return allowRemoteServers;
        }
    }

    /**
     * Emits the {@code -Dtrove.mcp.*} properties, plus the screenshot settings
     * when given (the game-test runs already carry those). The test list is the
     * client side of the gametest scan, honouring {@code @Only} / {@code @Disabled}
     * but not {@code -Pallay.gametest.tests}, read at execution time.
     */
    static final class McpJvmArgs implements CommandLineArgumentProvider, Serializable {
        private final Provider<File> scanResultFile;
        private final McpJvmSettings settings;
        private final ScreenshotJvmSettings screenshotSettings;

        McpJvmArgs(Provider<File> scanResultFile, McpJvmSettings settings,
                   ScreenshotJvmSettings screenshotSettings) {
            this.scanResultFile = scanResultFile;
            this.settings = settings;
            this.screenshotSettings = screenshotSettings;
        }

        @Override
        public Iterable<String> asArguments() {
            File scanJson = scanResultFile.get();
            List<String> tests = GameTestConfigurator.selectTests(
                    GameTestConfigurator.readField(scanJson, "clientGameTests"),
                    GameTestConfigurator.readField(scanJson, "onlyGameTests"),
                    GameTestConfigurator.readField(scanJson, "disabledGameTests"),
                    "");
            List<String> args = new ArrayList<>(List.of(
                    "-Dtrove.mcp.enabled=true",
                    "-Dtrove.mcp.port=" + settings.port(),
                    "-Dtrove.mcp.dir=" + settings.dir(),
                    "-Dtrove.mcp.tokenFile=" + settings.tokenFile(),
                    "-Dtrove.mcp.allowRemoteServers=" + settings.allowRemoteServers(),
                    "-Dtrove.mcp.tests=" + String.join(",", tests)));
            if (screenshotSettings != null) {
                args.addAll(screenshotSettings.jvmArgs());
            }
            return args;
        }
    }
}
