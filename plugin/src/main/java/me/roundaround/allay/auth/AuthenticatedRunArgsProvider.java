package me.roundaround.allay.auth;

import org.gradle.process.CommandLineArgumentProvider;

import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Substitutes a real Minecraft account into the launcher's
 * {@code --username} / {@code --uuid} / {@code --accessToken} /
 * {@code --userType} args at task-execution time (SPEC §5.12).
 *
 * <h2>CC contract</h2>
 *
 * Only {@link Serializable} field state — the credentials-file
 * {@link Path} — is captured. The cache hits, and on task execution
 * the live file is read, tokens refreshed if needed, fresh args
 * returned. The provider never carries token state across
 * configuration-cache entries; the cache only knows it depends on
 * the file's existence + content (declared as {@code @InputFile}
 * on the host task), not on the resolved arg values.
 *
 * <h2>Refresh chain</h2>
 *
 * On every {@link #asArguments()} call:
 * <ol>
 *   <li>Read credentials. If absent → fail loud with
 *       "{@code :allayLogin}" next-step.</li>
 *   <li>If MS access token is past expiry-skew, exchange the refresh
 *       token for fresh ones.</li>
 *   <li>If MC access token is past expiry-skew (or we just refreshed
 *       the MS token), re-do the XBL → XSTS → Mojang chain.</li>
 *   <li>Persist updated credentials back to disk so the next launch
 *       doesn't redo work.</li>
 *   <li>Emit the four-arg launcher pair.</li>
 * </ol>
 */
public class AuthenticatedRunArgsProvider
        implements CommandLineArgumentProvider, Serializable {

    private final String credentialsFilePath;
    private final String clientId;

    public AuthenticatedRunArgsProvider(Path credentialsFile) {
        this(credentialsFile, MicrosoftAuthClient.DEFAULT_CLIENT_ID);
    }

    public AuthenticatedRunArgsProvider(Path credentialsFile, String clientId) {
        this.credentialsFilePath = credentialsFile.toAbsolutePath().toString();
        this.clientId = clientId;
    }

    /**
     * Factory for the {@link MicrosoftAuthClient} used by {@link #asArguments()}.
     * Overridable to inject a test client pointed at a stub HTTP server;
     * production code always returns the default-URL client.
     */
    protected MicrosoftAuthClient createAuthClient() {
        return new MicrosoftAuthClient(
                clientId,
                MicrosoftAuthClient.DEFAULT_DEVICE_CODE_URL,
                MicrosoftAuthClient.DEFAULT_TOKEN_URL,
                MicrosoftAuthClient.DEFAULT_XBL_URL,
                MicrosoftAuthClient.DEFAULT_XSTS_URL,
                MicrosoftAuthClient.DEFAULT_MOJANG_LOGIN_URL,
                MicrosoftAuthClient.DEFAULT_PROFILE_URL);
    }

    @Override
    public Iterable<String> asArguments() {
        Path credentialsFile = Path.of(credentialsFilePath);
        CredentialsStore store = new CredentialsStore(credentialsFile.getParent());
        Optional<MinecraftCredentials> read = store.read();
        if (read.isEmpty()) {
            throw new MicrosoftAuthClient.AuthException(
                    "No Minecraft credentials at " + credentialsFile + "."
                            + " Run `./gradlew :allayLogin` once to sign in; the cached"
                            + " login then serves every Allay project on this machine.");
        }
        MinecraftCredentials current = read.get();
        Instant now = Instant.now();

        MicrosoftAuthClient client = createAuthClient();

        try {
            boolean dirty = false;

            // Step 1: refresh MS access token if expired.
            String msAccessToken = current.msAccessToken();
            Instant msExpiry = current.msAccessTokenExpiry();
            String refreshToken = current.refreshToken();
            boolean msRefreshed = false;
            if (current.isMsAccessTokenExpired(now)) {
                MicrosoftAuthClient.TokenResponse refreshed = client.refresh(refreshToken);
                msAccessToken = refreshed.accessToken();
                msExpiry = refreshed.accessTokenExpiry();
                if (refreshed.refreshToken() != null) {
                    refreshToken = refreshed.refreshToken();
                }
                msRefreshed = true;
                dirty = true;
            }

            // Step 2: re-do XBL → XSTS → Mojang chain if MC token expired
            // OR we just refreshed MS (because the new MS token invalidates
            // any cached MC session anchored on the old one — be safe).
            String mcAccessToken = current.mcAccessToken();
            Instant mcExpiry = current.mcAccessTokenExpiry();
            String uuid = current.uuid();
            String username = current.username();
            if (msRefreshed || current.isMcAccessTokenExpired(now)) {
                MicrosoftAuthClient.MinecraftSession session =
                        client.exchangeForMinecraftSession(msAccessToken);
                mcAccessToken = session.mcAccessToken();
                mcExpiry = session.mcAccessTokenExpiry();
                uuid = session.uuid();
                username = session.username();
                dirty = true;
            }

            if (dirty) {
                MinecraftCredentials updated = new MinecraftCredentials(
                        refreshToken, msAccessToken, msExpiry,
                        mcAccessToken, mcExpiry, uuid, username);
                store.write(updated);
            }

            return List.of(
                    "--username", username,
                    "--uuid", uuid,
                    "--accessToken", mcAccessToken,
                    "--userType", "msa");
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new MicrosoftAuthClient.AuthException(
                    "Authenticated launch failed during token refresh: " + e.getMessage()
                            + ". Re-run `./gradlew :allayLogin` if the problem persists.");
        }
    }
}
