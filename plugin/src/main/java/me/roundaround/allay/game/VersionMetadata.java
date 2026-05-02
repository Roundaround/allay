package me.roundaround.allay.game;

/**
 * Per-version Mojang launcher metadata (the JSON pointed at by each
 * {@link MojangManifest.VersionEntry#url()}).
 *
 * <p>Only the fields Phase 5 currently consumes are declared. Library
 * lists, JVM args, and the launcher main class will be added when the
 * tasks that need them land (resolveGameLibraries, run config generator).
 */
public record VersionMetadata(
        String id,
        Downloads downloads,
        AssetIndex assetIndex
) {

    public record Downloads(Download client, Download server) {
    }

    public record Download(String sha1, long size, String url) {
    }

    public record AssetIndex(String id, String sha1, long size, long totalSize, String url) {
    }
}
