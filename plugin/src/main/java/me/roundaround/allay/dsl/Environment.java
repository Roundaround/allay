package me.roundaround.allay.dsl;

import java.util.ArrayList;
import java.util.List;

/**
 * The physical environment(s) a mod supports, as one of Modrinth's nine
 * named cases. Set via {@code release.environment} — import this enum in
 * the consumer build script:
 * {@code import me.roundaround.allay.dsl.Environment} then e.g.
 * {@code environment.set(Environment.CLIENT_AND_SERVER)}.
 *
 * <p>Each case also carries the underlying Modrinth {@code client_side} /
 * {@code server_side} support levels ({@code required} / {@code optional} /
 * {@code unsupported}), from which the CurseForge per-file environment
 * ({@code Client} / {@code Server}) is derived (a side is included when it
 * isn't {@code unsupported}).
 */
public enum Environment {

    CLIENT_ONLY("required", "unsupported"),
    SERVER_ONLY("unsupported", "required"),
    DEDICATED_SERVER_ONLY("unsupported", "required"),
    CLIENT_AND_SERVER("required", "required"),
    SERVER_ONLY_CLIENT_OPTIONAL("optional", "required"),
    CLIENT_ONLY_SERVER_OPTIONAL("required", "optional"),
    CLIENT_OR_SERVER_PREFERS_BOTH("optional", "optional"),
    CLIENT_OR_SERVER("optional", "optional"),
    SINGLEPLAYER_ONLY("required", "unsupported");

    private final String clientSide;
    private final String serverSide;

    Environment(String clientSide, String serverSide) {
        this.clientSide = clientSide;
        this.serverSide = serverSide;
    }

    /** Modrinth {@code client_side} level: {@code required} / {@code optional} / {@code unsupported}. */
    public String clientSide() {
        return clientSide;
    }

    /** Modrinth {@code server_side} level. */
    public String serverSide() {
        return serverSide;
    }

    /** CurseForge environment slugs — the sides that aren't {@code unsupported}. */
    public List<String> curseforgeSides() {
        List<String> sides = new ArrayList<>();
        if (!"unsupported".equals(clientSide)) {
            sides.add("Client");
        }
        if (!"unsupported".equals(serverSide)) {
            sides.add("Server");
        }
        return sides;
    }
}
