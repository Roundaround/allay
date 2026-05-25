package me.roundaround.allay.auth;

import me.roundaround.allay.AllayTaskGroups;

import org.gradle.api.DefaultTask;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;

import java.nio.file.Path;

/**
 * Deletes the cached Microsoft credentials so the next
 * {@code :runClientAuthenticated} fails loud with a "{@code :allayLogin}
 * first" prompt. Useful when handing the machine to someone else, or
 * to force a re-auth after permission scopes change (SPEC §5.12).
 *
 * <p>Marked {@code notCompatibleWithConfigurationCache} because it
 * mutates a global file outside the project tree.
 */
public abstract class AllayLogoutTask extends DefaultTask {

    @Input
    public abstract Property<String> getAuthDir();

    public AllayLogoutTask() {
        setGroup(AllayTaskGroups.AUTH);
        setDescription("Forget the cached Minecraft credentials so :runClientAuthenticated requires :allayLogin again.");
        notCompatibleWithConfigurationCache(
                "AllayLogoutTask mutates a global file outside the project tree.");
    }

    @TaskAction
    public void logout() {
        Path authDir = Path.of(getAuthDir().get());
        CredentialsStore store = new CredentialsStore(authDir);
        if (store.delete()) {
            getLogger().lifecycle("Allay: cleared cached credentials at {}.", store.credentialsFile());
        } else {
            getLogger().lifecycle("Allay: no credentials to clear (none cached at {}).",
                    store.credentialsFile());
        }
    }
}
