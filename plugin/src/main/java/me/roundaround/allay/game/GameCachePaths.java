package me.roundaround.allay.game;

import java.nio.file.Path;

/**
 * Path layout under the per-Gradle-user-home game cache
 * ({@code {gradleUserHome}/caches/allay/game/}). Methods take the cache root as input so tasks can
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
 *     pack-version.json               (pack_version lifted from client.jar)
 *   assets/
 *     indexes/{indexId}.json
 *     objects/{2-char-prefix}/{full-hash}
 *   natives/{version}/{platform}/
 *   sources/{id}/
 *     client.jar                       (raw Vineflower decompile)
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

    /**
     * Sidecar holding the {@code pack_version} block lifted out of
     * {@link #clientJar(String)}'s internal {@code version.json}, written
     * by {@link ExtractPackVersionTask}. Kept beside the JAR it was read
     * from so {@code cleanGameArtifacts} evicts both together.
     */
    public Path packVersion(String id) {
        return root.resolve("versions").resolve(id).resolve("pack-version.json");
    }

    /**
     * Merged client+server JAR produced by
     * {@link me.roundaround.allay.game.MergeMinecraftJarsTask}. Carries
     * the dist-manifest the vineflower-plugins {@code add-onlyin}
     * plugin reads during decompile so {@code @OnlyIn} annotations
     * land in the source — required for's loader-source-patch
     * baseline alignment.
     */
    public Path joinedJar(String id) {
        return root.resolve("versions").resolve(id).resolve("joined.jar");
    }

    /**
     * Fabric's merged client+server JAR produced by
     * {@link me.roundaround.allay.game.MergeMinecraftJarsFabricTask} via
     * Fabric's stitch JarMerger. Carries {@code @net.fabricmc.api.Environment}
     * on side-specific members (matching Fabric Loom) instead of NeoForge's
     * {@code @OnlyIn} — so the Fabric compile/decompile path stays independent
     * of the NeoForge installertools merge.
     */
    public Path joinedFabricJar(String id) {
        return root.resolve("versions").resolve(id).resolve("joined-fabric.jar");
    }

    /**
     * The merged jar a decompile profile reads and its consumers compile
     * against: Fabric's stitch merge for {@code fabric}, installertools'
     * joined jar for {@code neoform} and {@code vanilla}.
     */
    public Path joinedJar(String id, String decompileProfileId) {
        return "fabric".equals(decompileProfileId) ? joinedFabricJar(id) : joinedJar(id);
    }

    /**
     * {@link #joinedJar(String, String)} with its LineNumberTables rewritten
     * onto that profile's decompiled sources (Loom's {@code -linemapped.jar}).
     * Per profile because each profile's decompile lays lines out differently.
     */
    public Path joinedLinemappedJar(String id, String decompileProfileId) {
        return root.resolve("versions").resolve(id).resolve("joined-" + decompileProfileId + "-linemapped.jar");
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

    // Version-scoped, NOT a shared root/libraries/ accumulator: every consumer of
    // this dir builds a classpath by globbing it (run / compile / datagen / sources
    // / loader-patch), so mixing two MC versions' libs here puts both (e.g.
    // authlib 7.0.63 AND 9.0.75) on one classpath and the stale one shadows the
    // current — a NoSuchMethodError at runtime. Keep each version's libs isolated.
    public Path librariesDir(String version) {
        return root.resolve("versions").resolve(version).resolve("libraries");
    }

    public Path nativesListFile(String version) {
        return root.resolve("versions").resolve(version).resolve("natives.txt");
    }

    /**
     * The raw decompiled client sources JAR for the given MC
     * version and decompile profile. One file per (version, profile)
     * pair, shared across every Allay-using project on this machine.
     *
     * @param decompileProfileId {@code "neoform"} or {@code "vanilla"}
     */
    public Path gameSourcesJar(String version, String decompileProfileId) {
        return root.resolve("sources").resolve(version).resolve(decompileProfileId).resolve("client.jar");
    }
}
