package me.roundaround.allay.publish;

import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

/**
 * Workflow 2 umbrella. Applies the same compatibility change to every
 * configured platform in one invocation, narrowable with {@code --platform}.
 * The per-host tasks ({@code updateModrinthCompatibility},
 * {@code updateCurseForgeCompatibility}) are the same logic scoped to one
 * platform. See {@link AbstractUpdateCompatibilityTask} for the shared
 * options + per-platform behavior.
 *
 * <p>This is a worker, not a {@code dependsOn} aggregator, because Gradle can't
 * forward {@code --add-version} (and friends) through a task's dependencies.
 */
@DisableCachingByDefault(because = "Network call — must run every invocation")
public abstract class UpdateCompatibilityTask extends AbstractUpdateCompatibilityTask {

    private String platformScope = "all";

    public UpdateCompatibilityTask() {
        setDescription("Updates an already-published version's game-version compatibility on every "
                + "configured platform (workflow 2).");
    }

    @Option(option = "platform",
            description = "Platform scope: modrinth, curseforge, or all (default).")
    public void setPlatformScope(String scope) {
        this.platformScope = scope;
    }

    @Override
    protected boolean modrinthInScope() {
        return platformScope.equals("all") || platformScope.equals("modrinth");
    }

    @Override
    protected boolean curseforgeInScope() {
        return platformScope.equals("all") || platformScope.equals("curseforge");
    }

    @Override
    protected String scopeError() {
        return "--platform must be modrinth, curseforge, or all — got '" + platformScope + "'";
    }
}
