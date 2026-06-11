package me.roundaround.allay.publish;

import org.gradle.work.DisableCachingByDefault;

/**
 * Workflow 2 for CurseForge only. CurseForge's upload API has no read
 * endpoint, so this sets the file's full MC set from {@code --add-version}
 * (always a replace); {@code --remove-version} is unsupported and an empty
 * set is refused. Best-effort — API failures warn, not fail. See
 * {@link AbstractUpdateCompatibilityTask}.
 */
@DisableCachingByDefault(because = "Network call — must run every invocation")
public abstract class UpdateCurseForgeCompatibilityTask extends AbstractUpdateCompatibilityTask {

    public UpdateCurseForgeCompatibilityTask() {
        setDescription("Updates an already-published CurseForge file's game-version compatibility "
                + "(workflow 2, best-effort).");
    }

    @Override
    protected boolean modrinthInScope() {
        return false;
    }

    @Override
    protected boolean curseforgeInScope() {
        return true;
    }
}
