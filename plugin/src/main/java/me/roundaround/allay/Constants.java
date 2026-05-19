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

    /**
     * Canonical SpongePowered Mixin coordinate for TR-017 loader-neutral
     * library subprojects (the new {@code configureForLoaderNeutralLibrary()}
     * mode). Per-loader subprojects don't consult this: they pick up
     * sponge-mixin through their loader's installer-libs / userdev
     * resolution path (Fabric reads {@code fabric-installer.json} from the
     * loader JAR; NeoForge / Forge read {@code config.json} from the
     * {@code -userdev.jar}). Loader-neutral subprojects bypass both paths
     * (no loader axis to pin a version against), so when one of them
     * imports {@code org.spongepowered.asm.mixin.*} — e.g. Trove's
     * {@code gui} module for its accessor mixins — Allay's loader-neutral
     * code path puts this coordinate on {@code compileOnly} explicitly.
     *
     * <p>Pinned to whatever the current curated Fabric loader (see
     * {@link me.roundaround.allay.versions.VersionDefaults}) bundles, so
     * the compile-time mixin API matches the runtime mixin API consumers
     * see when their loader-specific loader artifact applies the bytecode
     * transforms. Bump in lockstep with the {@code VersionDefaults} Fabric
     * loader entry.
     */
    public static final String LOADER_NEUTRAL_MIXIN_COORDINATE =
            "net.fabricmc:sponge-mixin:0.17.0+mixin.0.8.7";

    public static final class Repositories {
        // The self-hosted Maven name + URL used to live here as
        // ROUNDAROUND_NAME / ROUNDAROUND_URL defaults. They're now
        // configured per-consumer via the selfHostedMavenName +
        // selfHostedMavenUrl properties (SPEC §3.2 / §5.2 / §5.8) so the
        // plugin doesn't ship with a single-tenant default. The Roundaround
        // values can be opted into by setting selfHostedMavenUrl=
        // https://maven.rnda.dev/releases/ in ~/.gradle/gradle.properties.

        public static final String MOD_MENU_NAME = "ModMenu";
        public static final String MOD_MENU_URL = "https://maven.terraformersmc.com/releases/";

        /**
         * Mojang's library Maven — canonical home for the {@code com.mojang:*}
         * artifacts that aren't published to Central ({@code logging},
         * {@code authlib}, {@code datafixerupper}, {@code brigadier},
         * {@code patchy}, …). NeoForge / Forge launcher transitives (e.g.
         * {@code net.neoforged.fancymodloader:loader} demanding
         * {@code com.mojang:logging}) require this repo to resolve. Fabric
         * doesn't need it because its compileClasspath sources Mojang
         * classes through {@code GameArtifactConfigurator}'s out-of-band
         * download path, not through POM resolution.
         */
        public static final String MOJANG_LIBRARIES_NAME = "MojangLibraries";
        public static final String MOJANG_LIBRARIES_URL = "https://libraries.minecraft.net/";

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

    public static String fabricLoaderJUnitCoordinates(String version) {
        return "net.fabricmc:fabric-loader-junit:" + version;
    }

    /**
     * NeoForge's official testing framework
     * ({@code net.neoforged:testframework}). Wired onto
     * {@code testImplementation} when {@code init_loader_testing=true}
     * on {@code loader=neoforge}. Versioned in lockstep with the
     * {@code loader_version} property since the framework ships from the
     * same source tree as NeoForge itself.
     */
    public static String neoforgeTestFrameworkCoordinates(String version) {
        return "net.neoforged:testframework:" + version;
    }

    /**
     * Forge's testing framework. Forge ships its testframework module
     * alongside the loader artifact under the same Maven group; the
     * coordinate matches the loader version. Wired onto
     * {@code testImplementation} when {@code init_loader_testing=true}
     * on {@code loader=forge}.
     */
    public static String forgeTestFrameworkCoordinates(String version) {
        return "net.minecraftforge:testframework:" + version;
    }

    /**
     * QSL-side test bridge for Quilt — Quilt doesn't ship a first-party
     * JUnit harness yet, so consumers running tests on {@code loader=quilt}
     * use the Fabric harness (Quilt is loader-binary-compatible with
     * Fabric). Returned coordinate matches {@link #fabricLoaderJUnitCoordinates}.
     */
    public static String quiltLoaderJUnitCoordinates(String version) {
        return fabricLoaderJUnitCoordinates(version);
    }

    // The fabric-loader launcher coordinate moved to LoaderProfile.launcherCoordinate(),
    // which dispatches per active loader. This helper would be redundant.

    private Constants() {
    }
}
