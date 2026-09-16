package me.roundaround.allay;

/**
 * Canonical Gradle task-group names for Allay-registered tasks.
 *
 * <p>Tasks a user may invoke directly land under one of the named groups
 * below; background tasks (auto-run via the dependency chain) leave their
 * group unset so they fall into the IDE's "other tasks" bucket — out of
 * the way of the run / publish / setup workflows.
 *
 * <p>Group naming intentionally shares an {@code allay} prefix so the seven
 * sub-groups cluster together in IntelliJ's alphabetically-sorted Gradle
 * tool window.
 *
 * <p>The rule for whether a task carries a group: a consumer has a reason to
 * invoke it directly. Everything the dependency chain runs on their behalf
 * stays ungrouped, however visible it is in the build.
 */
public final class AllayTaskGroups {
    /**
     * Game-launching tasks ({@code runClient}, {@code runServer},
     * {@code runClient*}/{@code runServer*} variants).
     */
    public static final String RUN = "allay run";

    /**
     * Microsoft auth tasks for {@code runClientAuthenticated}
     * ({@code allayLogin}, {@code allayLogout}, {@code allayWhoami}).
     */
    public static final String AUTH = "allay auth";

    /**
     * Maven + mod-hosting publishing tasks ({@code publishLocal},
     * {@code publishRelease}, {@code publishMod}, {@code publishToModrinth},
     * {@code publishToCurseForge}, {@code updateModrinthCompatibility},
     * {@code updateCurseForgeCompatibility}, {@code updateCompatibility},
     * {@code updateModrinthDescription}, {@code updateCurseForgeDescription},
     * {@code updateDescription}, {@code openMavenLocalRepo}).
     */
    public static final String PUBLISHING = "allay publishing";

    /**
     * Scaffolding / one-shot regeneration tasks
     * ({@code allaySetup}, {@code allayResolveVersions},
     * {@code allayVerifyDerivedVersions}, {@code patchGameJarForInjection},
     * {@code genPatchedGameSources}, {@code prepareDevWorld},
     * {@code bootstrapLoaderSubprojects}, {@code updateInterfaceInjections},
     * {@code generateRunConfigs}).
     */
    public static final String SETUP = "allay setup";

    /**
     * Cache-wipe tasks ({@code cleanAllayCache}, {@code cleanGameArtifacts},
     * {@code deleteCachedPlugin}).
     */
    public static final String CLEANUP = "allay cleanup";

    /**
     * Loader-neutral data-generation tasks ({@code runData}).
     */
    public static final String DATAGEN = "allay datagen";

    /**
     * Game-test tasks ({@code runClientGameTests} — end-to-end client tests in a real
     * window; {@code runServerGameTests} — headless server {@code @GameTest}s;
     * {@code runIntegrationTests} — two-process client-against-server, experimental;
     * {@code scanGameTests} — reports what the scanner discovered). The run tasks
     * reuse the {@code runClient} / {@code runServer} launch and let trove-gametest
     * hijack startup via {@code -Dtrove.gametest.*} system properties.
     */
    public static final String TEST = "allay test";

    private AllayTaskGroups() {
    }
}
