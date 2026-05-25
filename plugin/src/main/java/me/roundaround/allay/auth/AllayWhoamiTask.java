package me.roundaround.allay.auth;

import me.roundaround.allay.AllayTaskGroups;

import org.gradle.api.DefaultTask;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Prints the currently-cached Microsoft / Minecraft identity (or "not
 * logged in") plus the next refresh window. Quick diagnostic — does
 * not touch the network (SPEC §5.12).
 *
 * <p>Marked {@code notCompatibleWithConfigurationCache} so the cache
 * doesn't make the output stale.
 */
public abstract class AllayWhoamiTask extends DefaultTask {

    @Input
    public abstract Property<String> getAuthDir();

    public AllayWhoamiTask() {
        setGroup(AllayTaskGroups.AUTH);
        setDescription("Print the cached Minecraft identity and token freshness.");
        notCompatibleWithConfigurationCache(
                "AllayWhoamiTask reads a live global file; cached output would be stale.");
    }

    @TaskAction
    public void whoami() {
        Path authDir = Path.of(getAuthDir().get());
        CredentialsStore store = new CredentialsStore(authDir);
        Optional<MinecraftCredentials> creds = store.read();
        if (creds.isEmpty()) {
            getLogger().lifecycle("Allay: not logged in. Run :allayLogin to sign in.");
            return;
        }
        MinecraftCredentials c = creds.get();
        Instant now = Instant.now();

        getLogger().lifecycle("Allay: signed in as {} (UUID {})", c.username(), c.uuid());
        getLogger().lifecycle("  Credentials file: {}", store.credentialsFile());
        getLogger().lifecycle("  Microsoft access token expires in {}",
                describeExpiry(c.msAccessTokenExpiry(), now));
        getLogger().lifecycle("  Minecraft access token expires in {}",
                describeExpiry(c.mcAccessTokenExpiry(), now));
        getLogger().lifecycle("  (Refresh token rotates on use, ~90-day window.)");
    }

    private static String describeExpiry(Instant expiry, Instant now) {
        if (expiry == null) {
            return "(unknown)";
        }
        Duration remaining = Duration.between(now, expiry);
        if (remaining.isNegative()) {
            return "EXPIRED (will refresh on next :runClientAuthenticated)";
        }
        long hours = remaining.toHours();
        long minutes = remaining.minusHours(hours).toMinutes();
        if (hours > 0) {
            return hours + "h " + minutes + "m";
        }
        return minutes + "m";
    }
}
