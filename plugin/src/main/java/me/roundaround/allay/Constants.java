package me.roundaround.allay;

/**
 * Hardcoded ecosystem knowledge: published artifact coordinates, repository
 * locations, default versions, dep-string formatters. These are *not* user
 * configuration — they're the universe Allay assumes consumers live in.
 *
 * <p>Lifted from {@code ../roundalib-gradle/.../util/Constants.java} with
 * the Loom-coupled constants stripped (the {@code MINECRAFT} configuration,
 * {@code FABRIC_LOOM} plugin id, {@code loom-cache} paths, and the
 * {@code LoomVersions.JETBRAINS_ANNOTATIONS} default).
 */
public final class Constants {

    /** Allay's published group ID. Same as the consumer mods that use it. */
    public static final String GROUP = "me.roundaround";

    /** Allay's published artifact ID. */
    public static final String ARTIFACT = "allay";

    /** The plugin id consumers apply via {@code id("me.roundaround.allay")}. */
    public static final String PLUGIN_ID = GROUP + "." + ARTIFACT;

    /**
     * Group ID of the auto-generated plugin marker artifact. Equal to the
     * plugin ID by Gradle's marker convention.
     */
    public static final String PLUGIN_MARKER_GROUP = PLUGIN_ID;

    /**
     * Default version of {@code org.jetbrains:annotations} when the consumer
     * doesn't override via the {@code jetbrains_annotations} property.
     * Bump this when JetBrains releases a new stable.
     */
    public static final String DEFAULT_JETBRAINS_ANNOTATIONS = "26.0.2";

    public static final class Repositories {
        public static final String ROUNDAROUND_NAME = "RoundaroundMaven";
        public static final String ROUNDAROUND_URL = "https://maven.rnda.dev/releases/";

        public static final String MOD_MENU_NAME = "ModMenu";
        public static final String MOD_MENU_URL = "https://maven.terraformersmc.com/releases/";

        // Per-loader official Mavens (FabricMC, NeoForged, MinecraftForge, QuiltMC) live
        // on LoaderProfile.repoName() / repoUrl() now — the active loader's repo gets
        // dispatched there.

        private Repositories() {
        }
    }

    /**
     * Convert a release-style semver to the matching snapshot. Strips a
     * trailing {@code .PATCH} segment and appends {@code -SNAPSHOT}.
     * Examples: {@code 2.0.0 → 2.0-SNAPSHOT}, {@code 1.5.3 → 1.5-SNAPSHOT}.
     * Versions that already end in non-numeric suffixes
     * ({@code 0.1.0-SNAPSHOT}) are returned unchanged.
     */
    public static String snapshotOf(String version) {
        return version.replaceAll("\\.\\d+$", "-SNAPSHOT");
    }

    /**
     * Coordinates of the plugin's own api-classifier jar that consumer
     * code compiles against (SPEC §5.1, §5.3).
     */
    public static String pluginApiCoordinates(String version) {
        return GROUP + ":" + ARTIFACT + ":" + version + ":api";
    }

    public static String jetbrainsAnnotationsCoordinates(String version) {
        return "org.jetbrains:annotations:" + version;
    }

    /**
     * Fabric API coordinate. Versions containing {@code +} are passed
     * through verbatim (the consumer pinned a specific game-version build);
     * otherwise the targeted Minecraft version is appended so the resolver
     * picks the matching artifact (SPEC §5.3).
     */
    public static String fabricApiCoordinates(String fabricVersion, String minecraftVersion) {
        if (fabricVersion.contains("+")) {
            return "net.fabricmc.fabric-api:fabric-api:" + fabricVersion;
        }
        return "net.fabricmc.fabric-api:fabric-api:" + fabricVersion + "+" + minecraftVersion;
    }

    public static String modMenuCoordinates(String version) {
        return "com.terraformersmc:modmenu:" + version;
    }

    public static String devLoginCoordinates(String version) {
        return "com.ptsmods:devlogin:" + version;
    }

    public static String fabricLoaderJUnitCoordinates(String version) {
        return "net.fabricmc:fabric-loader-junit:" + version;
    }

    // The fabric-loader launcher coordinate moved to LoaderProfile.launcherCoordinate(),
    // which dispatches per active loader. This helper would be redundant.

    private Constants() {
    }
}
