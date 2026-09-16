package me.roundaround.allay.publish.curseforge;

import java.util.List;
import java.util.Locale;

/**
 * CurseForge's "Environment" version group ({@code Client} / {@code Server}).
 * Every upload must carry at least one of these or the API rejects it with
 * {@code errorCode 1021}; {@link #BOTH} is the default for a mod that doesn't
 * narrow {@code release.environments}.
 */
public final class CurseForgeEnvironments {

    public static final String CLIENT = "Client";
    public static final String SERVER = "Server";
    public static final List<String> BOTH = List.of(CLIENT, SERVER);

    private CurseForgeEnvironments() {
    }

    /** Normalize a consumer-declared environment to CurseForge's slug casing; unknown values pass through. */
    public static String slug(String environment) {
        return switch (environment.trim().toLowerCase(Locale.ROOT)) {
            case "client" -> CLIENT;
            case "server" -> SERVER;
            default -> environment;
        };
    }
}
