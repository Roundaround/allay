package me.roundaround.allay.game;

import java.util.List;
import java.util.Optional;

/**
 * Index of every published Minecraft version, fetched from
 * {@code https://piston-meta.mojang.com/mc/game/version_manifest_v2.json}
 * and cached locally with an ETag sidecar.
 *
 * <p>Only the fields Allay actually uses are declared — Gson ignores the
 * rest at parse time. {@code time}, {@code releaseTime}, and
 * {@code complianceLevel} from the upstream schema are deliberately
 * omitted.
 */
public record MojangManifest(Latest latest, List<VersionEntry> versions) {

    public record Latest(String release, String snapshot) {
    }

    public record VersionEntry(String id, String type, String url, String sha1) {
    }

    /**
     * Resolves a version by id. Returns empty when the requested id isn't
     * in the manifest — caller decides whether to fail or retry with a
     * fresh fetch.
     */
    public Optional<VersionEntry> findVersion(String id) {
        if (versions == null) {
            return Optional.empty();
        }
        return versions.stream().filter(v -> id.equals(v.id())).findFirst();
    }
}
