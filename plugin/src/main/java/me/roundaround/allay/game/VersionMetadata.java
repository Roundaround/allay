package me.roundaround.allay.game;

import java.util.List;

/**
 * Per-version Mojang launcher metadata (the JSON pointed at by each
 * {@link MojangManifest.VersionEntry#url()}).
 *
 * <p>Field set covers everything Phase 5 currently needs: the game-jar
 * downloads, the asset index, and the libraries list (for
 * {@link ResolveGameLibrariesTask} + {@link ExtractNativesTask}). JVM
 * args / mainClass / javaVersion will be added when Phase 6's run config
 * generator lands.
 */
public record VersionMetadata(
        String id,
        Downloads downloads,
        AssetIndex assetIndex,
        List<Library> libraries
) {

    public record Downloads(Download client, Download server) {
    }

    public record Download(String sha1, long size, String url) {
    }

    public record AssetIndex(String id, String sha1, long size, long totalSize, String url) {
    }

    public record Library(String name, LibraryDownloads downloads, List<Rule> rules) {
    }

    public record LibraryDownloads(LibraryArtifact artifact) {
    }

    public record LibraryArtifact(String path, String sha1, long size, String url) {
    }

    public record Rule(String action, OsRule os) {
    }

    public record OsRule(String name, String arch, String version) {
    }
}
