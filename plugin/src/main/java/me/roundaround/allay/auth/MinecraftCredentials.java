package me.roundaround.allay.auth;

import java.io.Serializable;
import java.time.Instant;

/**
 * The persisted shape of one signed-in Microsoft / Mojang account.
 * Stored as JSON at {@code {gradleUserHome}/caches/allay/auth/credentials.json}
 * by {@link CredentialsStore}, read by {@link AuthenticatedRunArgsProvider}
 * at task-execution time to populate {@code --username} / {@code --uuid}
 * / {@code --accessToken} / {@code --userType msa} on the launcher
 * command line (SPEC §5.12).
 *
 * <p>Field semantics:
 *
 * <ul>
 *   <li>{@link #refreshToken} — Microsoft OAuth refresh token, ~90-day
 *       TTL. Long-lived; used to mint fresh access tokens silently when
 *       the access token expires.</li>
 *   <li>{@link #msAccessToken} / {@link #msAccessTokenExpiry} —
 *       Microsoft OAuth access token, ~1-hour TTL. Used as the bearer
 *       to start the Xbox Live → XSTS → Mojang exchange chain.</li>
 *   <li>{@link #mcAccessToken} / {@link #mcAccessTokenExpiry} —
 *       Mojang/Minecraft Services access token, ~24-hour TTL. This is
 *       what actually authenticates the game session; it's what
 *       {@code --accessToken} on the launcher CLI receives.</li>
 *   <li>{@link #uuid} — the player's Minecraft account UUID. Fixed per
 *       account; refreshed alongside identity in case of name change.</li>
 *   <li>{@link #username} — current gamertag. Refreshed alongside
 *       {@link #uuid} from {@code /minecraft/profile}.</li>
 * </ul>
 *
 * <p>The {@link Serializable} contract pairs with the
 * configuration-cache story: {@link AuthenticatedRunArgsProvider} is a
 * {@link Serializable} {@code CommandLineArgumentProvider}, and on a
 * cache hit the provider's field state must round-trip cleanly.
 */
public record MinecraftCredentials(
        String refreshToken,
        String msAccessToken,
        Instant msAccessTokenExpiry,
        String mcAccessToken,
        Instant mcAccessTokenExpiry,
        String uuid,
        String username
) implements Serializable {

    /**
     * Skew applied to the expiry comparison so we refresh slightly
     * BEFORE the token actually expires — avoids the race where the
     * token is valid at the check but the request lands at the server
     * a second later when it's no longer accepted.
     */
    private static final java.time.Duration EXPIRY_SKEW = java.time.Duration.ofMinutes(2);

    /**
     * {@code true} when the Microsoft access token is past
     * (expiry - 2 min). Drives whether to short-circuit the refresh
     * chain or hit the token endpoint again.
     */
    public boolean isMsAccessTokenExpired(Instant now) {
        return msAccessTokenExpiry == null
                || !now.isBefore(msAccessTokenExpiry.minus(EXPIRY_SKEW));
    }

    /**
     * {@code true} when the Mojang access token is past
     * (expiry - 2 min). When this returns {@code true} but
     * {@link #isMsAccessTokenExpired(Instant)} returns {@code false},
     * the refresh path can skip the MS-token step and re-do only the
     * XBL → XSTS → Mojang half.
     */
    public boolean isMcAccessTokenExpired(Instant now) {
        return mcAccessTokenExpiry == null
                || !now.isBefore(mcAccessTokenExpiry.minus(EXPIRY_SKEW));
    }
}
