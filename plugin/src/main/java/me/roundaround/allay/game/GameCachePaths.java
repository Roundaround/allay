package me.roundaround.allay.game;

import java.nio.file.Path;

/**
 * Path layout under the per-Gradle-user-home game cache
 * ({@code {gradleUserHome}/caches/allay/game/}; SPEC §"Filesystem
 * conventions"). Methods take the cache root as input so tasks can
 * declare it as a {@code DirectoryProperty} and stay configuration-cache
 * friendly — no implicit reads of the Gradle user home from inside the
 * helper.
 *
 * <p>Layout:
 * <pre>
 * {root}/
 *   version_manifest_v2.json          + .etag sidecar
 *   versions/{id}/
 *     version.json
 *     client.jar
 *     server.jar
 *   assets/
 *     indexes/{indexId}.json
 *     objects/{2-char-prefix}/{full-hash}
 *   natives/{version}/{platform}/
 * </pre>
 */
public final class GameCachePaths {

    private final Path root;

    private GameCachePaths(Path root) {
        this.root = root;
    }

    public static GameCachePaths under(Path gameCacheRoot) {
        return new GameCachePaths(gameCacheRoot);
    }

    public Path root() {
        return root;
    }

    public Path versionManifest() {
        return root.resolve("version_manifest_v2.json");
    }

    public Path versionManifestEtag() {
        return root.resolve("version_manifest_v2.json.etag");
    }

    public Path versionMetadata(String id) {
        return root.resolve("versions").resolve(id).resolve("version.json");
    }

    public Path clientJar(String id) {
        return root.resolve("versions").resolve(id).resolve("client.jar");
    }

    public Path serverJar(String id) {
        return root.resolve("versions").resolve(id).resolve("server.jar");
    }

    public Path assetIndex(String indexId) {
        return root.resolve("assets/indexes").resolve(indexId + ".json");
    }

    public Path assetObject(String hash) {
        if (hash == null || hash.length() < 2) {
            throw new IllegalArgumentException("Asset hash must be at least 2 chars: " + hash);
        }
        return root.resolve("assets/objects").resolve(hash.substring(0, 2)).resolve(hash);
    }

    public Path nativesDir(String version, String platform) {
        return root.resolve("natives").resolve(version).resolve(platform);
    }

    public Path assetIndexesDir() {
        return root.resolve("assets/indexes");
    }

    public Path assetObjectsDir() {
        return root.resolve("assets/objects");
    }

    public Path librariesDir() {
        return root.resolve("libraries");
    }

    public Path nativesListFile(String version) {
        return root.resolve("versions").resolve(version).resolve("natives.txt");
    }
}
