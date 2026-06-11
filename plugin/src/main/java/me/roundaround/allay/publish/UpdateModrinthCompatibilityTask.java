package me.roundaround.allay.publish;

import org.gradle.work.DisableCachingByDefault;

/**
 * Workflow 2 for Modrinth only. Reads the published version's existing
 * {@code game_versions}, applies {@code --add-version}/{@code --remove-version}/
 * {@code --replace}, and patches the merged set. See
 * {@link AbstractUpdateCompatibilityTask} for the full option surface.
 */
@DisableCachingByDefault(because = "Network call — must run every invocation")
public abstract class UpdateModrinthCompatibilityTask extends AbstractUpdateCompatibilityTask {

    public UpdateModrinthCompatibilityTask() {
        setDescription("Updates an already-published Modrinth version's game-version compatibility (workflow 2).");
    }

    @Override
    protected boolean modrinthInScope() {
        return true;
    }

    @Override
    protected boolean curseforgeInScope() {
        return false;
    }
}
