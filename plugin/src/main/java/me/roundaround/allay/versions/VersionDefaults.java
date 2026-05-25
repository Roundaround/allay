package me.roundaround.allay.versions;

import org.gradle.api.GradleException;

import java.nio.file.Path;

/**
 * Resolves {@code =latest} version sentinels against the per-user
 * version cache populated by {@code :allayResolveVersions}. Consumers
 * opt in by setting the literal {@code "latest"} as the value of a
 * version property in {@code gradle.properties}:
 *
 * <pre>{@code
 *   minecraft_version=26.1.2
 *   loader=fabric
 *   loader_version=latest
 *   fabric_version=latest
 *   mod_menu_version=latest
 * }</pre>
 *
 * <p>Resolution reads the per-user cache at
 * {@code {gradleUserHome}/caches/allay/versions/{minecraftVersion}.json}.
 * When no cache file exists, the resolver throws an actionable
 * {@link GradleException} directing the user to run
 * {@code :allayResolveVersions}. This task must be run after every
 * {@code minecraft_version} change.
 *
 * <p>Sentinel-matching is case-insensitive so {@code latest},
 * {@code Latest}, and {@code LATEST} are all accepted; whitespace is
 * trimmed.
 */
public final class VersionDefaults {

    /**
     * Literal value a consumer sets in {@code gradle.properties} to opt
     * into resolved defaults for the property in question.
     */
    public static final String SENTINEL = "latest";

    /**
     * Per-loader loader version pinning. Each field carries the loader's
     * own {@code loader_version} value at the targeted MC version;
     * {@code null} means the cache has no value for this combination.
     */
    public record LoaderVersions(
            String fabric,
            String neoforge,
            String forge) {
    }

    /**
     * One row of the cache: resolved loader + addon versions for a
     * single Minecraft target. Fields may be {@code null} when the
     * fetcher couldn't resolve a value for that combination.
     */
    public record VersionPairing(
            LoaderVersions loaders,
            String fabricApi,
            String modMenu) {
    }

    /**
     * True when {@code value} is the resolved-default sentinel
     * ({@link #SENTINEL}). Whitespace-tolerant; case-insensitive.
     */
    public static boolean isSentinel(String value) {
        return value != null && SENTINEL.equalsIgnoreCase(value.trim());
    }

    /**
     * Returns the loader version for the chosen loader at the chosen MC
     * version. Throws {@link GradleException} with an actionable message
     * when the cache is missing, the loader name isn't one Allay
     * supports, or the cache has no value for the combination.
     */
    public static String resolveLoaderVersion(String minecraftVersion, String loaderName, Path cacheRoot) {
        if (minecraftVersion == null) {
            throw new GradleException(
                    "Allay: loader_version=" + SENTINEL + " requested but minecraft_version"
                            + " is not set. Set minecraft_version in gradle.properties.");
        }
        VersionPairing pairing = requireCached(minecraftVersion, cacheRoot, "loader_version");
        LoaderVersions loaders = pairing.loaders();
        if (loaderName == null) {
            loaderName = "fabric";
        }
        String resolved = switch (loaderName) {
            case "fabric" -> loaders.fabric();
            case "neoforge" -> loaders.neoforge();
            case "forge" -> loaders.forge();
            default -> throw new GradleException(
                    "Allay: loader_version=" + SENTINEL + " requested but loader=\""
                            + loaderName + "\" is unknown."
                            + " Allay supports fabric, neoforge, forge.");
        };
        if (resolved == null) {
            throw missing(minecraftVersion, "loader_version");
        }
        return resolved;
    }

    /**
     * Resolve {@code fabric_version=latest} for the given MC version.
     * Throws {@link GradleException} when the cache is missing or has
     * no Fabric API value for the targeted MC version.
     */
    public static String resolveFabricApi(String minecraftVersion, Path cacheRoot) {
        if (minecraftVersion == null) {
            throw new GradleException(
                    "Allay: fabric_version=" + SENTINEL + " requested but minecraft_version"
                            + " is not set. Set minecraft_version in gradle.properties.");
        }
        VersionPairing pairing = requireCached(minecraftVersion, cacheRoot, "fabric_version");
        if (pairing.fabricApi() == null) {
            throw missing(minecraftVersion, "fabric_version");
        }
        return pairing.fabricApi();
    }

    /**
     * Resolve {@code mod_menu_version=latest} for the given MC version.
     * Throws {@link GradleException} when the cache is missing or has
     * no ModMenu value for the targeted MC version.
     */
    public static String resolveModMenu(String minecraftVersion, Path cacheRoot) {
        if (minecraftVersion == null) {
            throw new GradleException(
                    "Allay: mod_menu_version=" + SENTINEL + " requested but minecraft_version"
                            + " is not set. Set minecraft_version in gradle.properties.");
        }
        VersionPairing pairing = requireCached(minecraftVersion, cacheRoot, "mod_menu_version");
        if (pairing.modMenu() == null) {
            throw missing(minecraftVersion, "mod_menu_version");
        }
        return pairing.modMenu();
    }

    /**
     * Returns the cached pairing for a given MC version, or {@code null}
     * when no cache file exists. Used by the early-warning check in
     * {@code AllayPlugin} — callers that need an actionable error use
     * {@link #requireCached} instead.
     */
    public static VersionPairing get(String minecraftVersion, Path cacheRoot) {
        if (cacheRoot == null) {
            return null;
        }
        return VersionDefaultsCache.readOrNull(
                VersionDefaultsCache.resolve(cacheRoot, minecraftVersion));
    }

    /**
     * Read the per-user cache for the given MC version. Throws
     * {@link GradleException} when no cache file exists — directing
     * the user to run {@code :allayResolveVersions}.
     */
    private static VersionPairing requireCached(String minecraftVersion, Path cacheRoot, String propertyName) {
        if (cacheRoot == null) {
            throw cacheMissing(minecraftVersion, null, propertyName);
        }
        java.nio.file.Path cachePath = VersionDefaultsCache.resolve(cacheRoot, minecraftVersion);
        VersionPairing cached = VersionDefaultsCache.readOrNull(cachePath);
        if (cached == null) {
            throw cacheMissing(minecraftVersion, cachePath, propertyName);
        }
        return cached;
    }

    private static GradleException cacheMissing(String minecraftVersion, java.nio.file.Path cachePath, String propertyName) {
        String pathDisplay = cachePath != null
                ? cachePath.toString()
                : "<gradleUserHome>/caches/allay/versions/" + minecraftVersion + ".json";
        return new GradleException(
                "Allay: " + propertyName + "=" + SENTINEL + " requested for"
                        + " minecraft_version=" + minecraftVersion
                        + " but no version cache exists.\n\n"
                        + "Expected cache file: " + pathDisplay + "\n\n"
                        + "Fix: run `./gradlew allayResolveVersions` to fetch the latest\n"
                        + "versions from the canonical mavens for MC " + minecraftVersion + ".\n"
                        + "This task must be run after every minecraft_version change.\n\n"
                        + "Alternatively, set " + propertyName + " to an explicit version"
                        + " in gradle.properties.");
    }

    private static GradleException missing(String minecraftVersion, String propertyName) {
        return new GradleException(
                "Allay: " + propertyName + "=" + SENTINEL + " requested for"
                        + " minecraft_version=" + minecraftVersion
                        + " but the version cache has no value for this field.\n\n"
                        + "Fix: run `./gradlew allayResolveVersions` to refresh the\n"
                        + "per-user cache. This task must be run after every\n"
                        + "minecraft_version change.\n\n"
                        + "Alternatively, set " + propertyName + " to an explicit version"
                        + " in gradle.properties.");
    }

    private VersionDefaults() {
    }
}
