package me.roundaround.allay.publish;

import java.nio.file.Path;
import java.util.List;

/**
 * Per-version metadata shared between the Modrinth and CurseForge upload
 * flows. Pure data — no I/O, no Gradle
 * types, so the upload tasks can build it from extension state and the
 * platform clients can serialize it however they need.
 *
 * @param displayName        The version title, composed as
 *                           {@code "{modVersion} for {mcRange} {Loader}"}
 *                           (e.g. {@code "2.0.0 for 26.1-26.1.2 Fabric"}).
 *                           Additional attachments append {@code " ({label})"}.
 * @param versionNumber      The unique slug, composed as
 *                           {@code "{modVersion}+{minecraftVersion}-{loaderId}"}
 *                           (e.g. {@code "2.0.0+26.1-fabric"}).
 * @param gameVersions       From {@code release.gameVersions} (default
 *                           {@code [minecraftVersion]}).
 * @param loaders            From {@code release.loaders} (default {@code [activeLoaderId]}).
 * @param versionType        {@code "release"}, {@code "beta"}, or {@code "alpha"}, inferred
 *                           from the mod version when not explicitly set.
 * @param changelog          Contents of {@code release.changelogFile} or empty string.
 *                           Markdown preserved.
 * @param attachments        Files to upload. The first is the primary (becomes the
 *                           "main" version artifact); subsequent ones are additional
 *                           files (optional sources JAR).
 */
public record ReleaseMetadata(
        String displayName,
        String versionNumber,
        List<String> gameVersions,
        List<String> loaders,
        String versionType,
        String changelog,
        List<Attachment> attachments
) {

    /**
     * One file the upload task wants attached to the version. {@code label}
     * is just a human-readable tag for log output (e.g. {@code "primary"},
     * {@code "sources"}).
     */
    public record Attachment(Path file, String label) {
    }

    /** Pick the {@code release}/{@code beta}/{@code alpha} bucket from a mod-version string. */
    public static String inferVersionType(String modVersion) {
        if (modVersion == null) return "release";
        String lower = modVersion.toLowerCase();
        if (lower.contains("-alpha")) return "alpha";
        if (lower.contains("-beta")) return "beta";
        return "release";
    }
}
