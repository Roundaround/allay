package me.roundaround.allay.versions;

import org.gradle.api.GradleException;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Curated table of "known good" version pairings for each supported
 * Minecraft target (AL-010 half 1). Consumers opt in to using the
 * curated values by setting the literal {@code "latest"} as the value
 * of an optional version property in {@code gradle.properties}:
 *
 * <pre>{@code
 *   minecraft_version=26.1
 *   loader=fabric
 *   loader_version=latest
 *   fabric_version=latest
 *   mod_menu_version=latest
 * }</pre>
 *
 * <p>The plugin resolves each {@code latest} sentinel against this table
 * (see {@link me.roundaround.allay.AllayProperties}). When the table has
 * no entry for the targeted Minecraft version (or the chosen loader, or
 * the requested addon), the resolver throws an actionable
 * {@link GradleException} so consumers know whether to pick a different
 * MC version or set the property explicitly.
 *
 * <h2>Maintenance</h2>
 *
 * <p>The table is hand-curated: when a new Minecraft version becomes a
 * supported target, append a row to {@link #buildTable()}. The companion
 * {@code :allayResolveVersions} maintainer task (AL-010 half 2) is
 * intended to pull live values from the canonical mavens and stash them
 * in a per-user cache that the resolver consults before falling back to
 * this hardcoded table. Until that lands, this class is the only source
 * of curated defaults.
 *
 * <p>Sentinel-matching is case-insensitive so {@code latest},
 * {@code Latest}, and {@code LATEST} are all accepted; whitespace is
 * trimmed.
 */
public final class VersionDefaults {

    /**
     * Literal value a consumer sets in {@code gradle.properties} to opt
     * into curated defaults for the property in question.
     */
    public static final String SENTINEL = "latest";

    /**
     * Per-loader loader version pinning. Each field carries the loader's
     * own {@code loader_version} value at the targeted MC version;
     * {@code null} means the table has not yet validated a value for
     * this combination — the resolver throws with a "set
     * loader_version explicitly" message rather than guessing.
     */
    public record LoaderVersions(
            String fabric,
            String neoforge,
            String forge) {
    }

    /**
     * One row of the table: known good loader + addon versions for a
     * single Minecraft target. Fields may be {@code null} when no
     * version has been validated for that combination.
     */
    public record VersionPairing(
            LoaderVersions loaders,
            String fabricApi,
            String modMenu) {
    }

    private static final Map<String, VersionPairing> TABLE = buildTable();

    private static Map<String, VersionPairing> buildTable() {
        Map<String, VersionPairing> table = new LinkedHashMap<>();

        // Minecraft 26.1 — Allay's first first-class target.
        //   fabric:     fabric-loader 0.18.5 (current stable; matches invisible-frames@HEAD)
        //   neoforge:   26.1.2.41-beta (current beta channel; matches examplemod@HEAD)
        //   forge:      62.0.9 (forge component of the 26.1-62.0.9 maven coord; matches examplemod@HEAD)
        //   fabricApi:  0.148.0+26.1.2 (matches the current fabric-loader stable)
        //   modMenu:    18.0.0-alpha.8 (latest published com.terraformersmc:modmenu;
        //               tracks the MC 26.1 era — bump to a stable when one ships)
        table.put("26.1", new VersionPairing(
                new LoaderVersions("0.18.5", "26.1.2.41-beta", "62.0.9"),
                "0.148.0+26.1.2",
                "18.0.0-alpha.8"));

        return Collections.unmodifiableMap(table);
    }

    /**
     * True when {@code value} is the curated-default sentinel
     * ({@link #SENTINEL}). Whitespace-tolerant; case-insensitive.
     */
    public static boolean isSentinel(String value) {
        return value != null && SENTINEL.equalsIgnoreCase(value.trim());
    }

    /**
     * Returns the loader version for the chosen loader at the chosen MC
     * version. Throws {@link GradleException} with an actionable message
     * when the MC version is unknown, the loader name isn't one Allay
     * supports, or the table has no value validated for the combination.
     *
     * <p>{@code minecraftVersion} and {@code loaderName} may be
     * {@code null} when called from the resolved-Provider accessors in
     * {@code AllayProperties} (which pass {@code .getOrNull()} of the
     * upstream property providers). A null is reported as an actionable
     * "set the prerequisite property" message rather than allowed to
     * propagate as an opaque NullPointerException — the user who set
     * {@code loader_version=latest} without {@code minecraft_version}
     * needs to know which knob to fix.
     *
     * <p>{@code cacheRoot} (AL-010 half 2) points at the
     * {@code {gradleUserHome}/caches/allay} directory; when non-null,
     * the resolver loads
     * {@code {cacheRoot}/versions/{minecraftVersion}.json} (if it
     * exists) and merges those values OVER the static table on a
     * per-field basis. {@code null} skips the cache lookup entirely —
     * the unit-test signature {@link #resolveLoaderVersion(String, String)}
     * is a convenience overload that passes {@code null} so tests can
     * exercise the static-table-only path without filesystem setup.
     */
    public static String resolveLoaderVersion(String minecraftVersion, String loaderName, Path cacheRoot) {
        if (minecraftVersion == null) {
            throw new GradleException(
                    "Allay: loader_version=" + SENTINEL + " requested but minecraft_version"
                            + " is not set. Set minecraft_version in gradle.properties.");
        }
        VersionPairing pairing = requireMerged(minecraftVersion, cacheRoot, "loader_version");
        LoaderVersions loaders = pairing.loaders();
        // loaderName falls back to "fabric" (the documented default of
        // the `loader` property) so a resolved-Provider read with the
        // raw Provider absent still produces a deterministic answer.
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
            throw new GradleException(
                    "Allay: loader_version=" + SENTINEL + " requested for loader=" + loaderName
                            + " at minecraft_version=" + minecraftVersion
                            + " but no value is available for this combination.\n\n"
                            + "Fix: run `./gradlew allayResolveVersions` to refresh the\n"
                            + "per-user cache. This task must be run after every\n"
                            + "minecraft_version change.\n\n"
                            + "Alternatively, set loader_version to an explicit version"
                            + " in gradle.properties.");
        }
        return resolved;
    }

    /** No-cache convenience overload — used by tests that don't need filesystem setup. */
    public static String resolveLoaderVersion(String minecraftVersion, String loaderName) {
        return resolveLoaderVersion(minecraftVersion, loaderName, null);
    }

    /**
     * Resolve {@code fabric_version=latest} for the given MC version.
     * Throws {@link GradleException} when the MC version is unknown,
     * absent, or neither the table nor the cache has a Fabric API
     * value validated for it. See {@link #resolveLoaderVersion(String,
     * String, Path)} for the {@code cacheRoot} semantics.
     */
    public static String resolveFabricApi(String minecraftVersion, Path cacheRoot) {
        if (minecraftVersion == null) {
            throw new GradleException(
                    "Allay: fabric_version=" + SENTINEL + " requested but minecraft_version"
                            + " is not set. Set minecraft_version in gradle.properties.");
        }
        VersionPairing pairing = requireMerged(minecraftVersion, cacheRoot, "fabric_version");
        if (pairing.fabricApi() == null) {
            throw missing(minecraftVersion, "fabric_version");
        }
        return pairing.fabricApi();
    }

    /** No-cache convenience overload — used by tests that don't need filesystem setup. */
    public static String resolveFabricApi(String minecraftVersion) {
        return resolveFabricApi(minecraftVersion, null);
    }

    /**
     * Resolve {@code mod_menu_version=latest} for the given MC version.
     * Throws {@link GradleException} when the MC version is unknown,
     * absent, or neither the table nor the cache has a ModMenu value
     * validated for it.
     */
    public static String resolveModMenu(String minecraftVersion, Path cacheRoot) {
        if (minecraftVersion == null) {
            throw new GradleException(
                    "Allay: mod_menu_version=" + SENTINEL + " requested but minecraft_version"
                            + " is not set. Set minecraft_version in gradle.properties.");
        }
        VersionPairing pairing = requireMerged(minecraftVersion, cacheRoot, "mod_menu_version");
        if (pairing.modMenu() == null) {
            throw missing(minecraftVersion, "mod_menu_version");
        }
        return pairing.modMenu();
    }

    /** No-cache convenience overload — used by tests that don't need filesystem setup. */
    public static String resolveModMenu(String minecraftVersion) {
        return resolveModMenu(minecraftVersion, null);
    }

    /**
     * Returns the full pairing for a given MC version, or {@code null}
     * when the version isn't in the table. The resolvers above prefer
     * the {@link #require} path because it produces actionable errors;
     * this accessor exists for reporting tasks and tests.
     */
    public static VersionPairing get(String minecraftVersion) {
        return TABLE.get(minecraftVersion);
    }

    /** Minecraft versions the table currently knows about. */
    public static Set<String> knownMinecraftVersions() {
        return Collections.unmodifiableSet(TABLE.keySet());
    }

    private static VersionPairing require(String minecraftVersion, String propertyName) {
        VersionPairing pairing = TABLE.get(minecraftVersion);
        if (pairing == null) {
            throw new GradleException(
                    "Allay: " + propertyName + "=" + SENTINEL + " requested for"
                            + " minecraft_version=" + minecraftVersion
                            + " but the curated table has no row for this version."
                            + " Known versions: " + knownMinecraftVersions() + "."
                            + " Set " + propertyName + " explicitly or use a known"
                            + " minecraft_version.");
        }
        return pairing;
    }

    /**
     * Merge the cache row over the static table row and return the
     * effective pairing. {@code cacheRoot} of {@code null} skips the
     * cache lookup. The cache CAN provide a row for an MC version the
     * static table doesn't know about — in that case the base is null,
     * the cache becomes the effective pairing, and a missing cache
     * field surfaces the same actionable error as the static-table-
     * missing case but pointing at the {@code :allayResolveVersions}
     * task for refresh.
     */
    private static VersionPairing requireMerged(String minecraftVersion, Path cacheRoot, String propertyName) {
        VersionPairing base = TABLE.get(minecraftVersion);
        VersionPairing cached = cacheRoot == null
                ? null
                : VersionDefaultsCache.readOrNull(VersionDefaultsCache.resolve(cacheRoot, minecraftVersion));
        VersionPairing merged = VersionDefaultsCache.merge(base, cached);
        if (merged == null) {
            String cachePath = cacheRoot == null
                    ? "<gradleUserHome>/caches/allay/versions/" + minecraftVersion + ".json"
                    : VersionDefaultsCache.resolve(cacheRoot, minecraftVersion).toString();
            throw new GradleException(
                    "Allay: " + propertyName + "=" + SENTINEL + " requested for"
                            + " minecraft_version=" + minecraftVersion
                            + " but no version data is available.\n\n"
                            + "The curated table does not cover MC " + minecraftVersion
                            + " (known: " + knownMinecraftVersions() + "),\n"
                            + "and no per-user cache exists at: " + cachePath + "\n\n"
                            + "Fix: run `./gradlew allayResolveVersions` to fetch the latest\n"
                            + "versions from the canonical mavens for MC " + minecraftVersion + ".\n"
                            + "This task must be run after every minecraft_version change.\n\n"
                            + "Alternatively, set " + propertyName + " to an explicit version"
                            + " in gradle.properties.");
        }
        return merged;
    }

    private static GradleException missing(String minecraftVersion, String propertyName) {
        return new GradleException(
                "Allay: " + propertyName + "=" + SENTINEL + " requested for"
                        + " minecraft_version=" + minecraftVersion
                        + " but the resolved version data has no value for this field.\n\n"
                        + "Fix: run `./gradlew allayResolveVersions` to refresh the\n"
                        + "per-user cache. This task must be run after every\n"
                        + "minecraft_version change.\n\n"
                        + "Alternatively, set " + propertyName + " to an explicit version"
                        + " in gradle.properties.");
    }

    private VersionDefaults() {
    }
}
