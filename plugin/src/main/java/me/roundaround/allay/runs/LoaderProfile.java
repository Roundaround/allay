package me.roundaround.allay.runs;

/**
 * Catalog of every Minecraft mod loader Allay supports (SPEC §5.16,
 * "Loader matrix" in TASKS.md). One Allay-applied project resolves to
 * exactly one entry here via {@link #byId(String)} on the {@code loader}
 * property; the resolved profile drives per-loader Maven repo selection,
 * launcher dependency coordinates, run-config main classes + program
 * args, mod-manifest format, and which optional add-on properties are
 * honored.
 *
 * <h2>Per-loader run-config layout</h2>
 *
 * Fabric and Quilt expose a simple "main class is the entry point"
 * launcher: {@link #clientMainClass()} / {@link #serverMainClass()} get
 * launched directly, no extra bootstrap arguments needed. The dev marker
 * is a single {@code -D...=true} system property
 * ({@link #developmentJvmArg()}).
 *
 * <p>NeoForge and Forge use {@code BootstrapLauncher} as the JVM entry
 * point and select the actual launch behavior via a
 * {@code --launchTarget <name>} program argument. Allay supplies that
 * arg automatically through {@link #clientLaunchTarget()} /
 * {@link #serverLaunchTarget()}; for Fabric/Quilt these return {@code null}
 * so the run-config code knows to skip the extra arg. The dev marker
 * still flows through {@link #developmentJvmArg()}.
 *
 * <p>All four loaders are first-class for the manifest-patching, source-
 * manifest-updating, library-bundling, and mod-hosting-publishing paths.
 * Quilt is the one stretch loader: its launcher classes mirror Fabric's
 * (Quilt forked Fabric loader) but a real Quilt-only consumer hasn't
 * been wired through the suite yet — the values below are documented
 * defaults.
 */
public enum LoaderProfile {

    FABRIC(
            "fabric",
            "FabricMC", "https://maven.fabricmc.net/",
            "net.fabricmc", "fabric-loader",
            "net.fabricmc.loader.impl.launch.knot.KnotClient",
            "net.fabricmc.loader.impl.launch.knot.KnotServer",
            /* clientLaunchTarget */ null,
            /* serverLaunchTarget */ null,
            "fabric.mod.json",
            "-Dfabric.development=true",
            /* fabricCompatibleAddons */ true),

    NEOFORGE(
            "neoforge",
            "NeoForged", "https://maven.neoforged.net/releases/",
            "net.neoforged", "neoforge",
            "cpw.mods.bootstraplauncher.BootstrapLauncher",
            "cpw.mods.bootstraplauncher.BootstrapLauncher",
            /* clientLaunchTarget */ "neoforgeclientdev",
            /* serverLaunchTarget */ "neoforgeserverdev",
            "META-INF/neoforge.mods.toml",
            "-Dfml.production=false",
            /* fabricCompatibleAddons */ false),

    FORGE(
            "forge",
            "MinecraftForge", "https://maven.minecraftforge.net/",
            "net.minecraftforge", "forge",
            "cpw.mods.bootstraplauncher.BootstrapLauncher",
            "cpw.mods.bootstraplauncher.BootstrapLauncher",
            /* clientLaunchTarget */ "forgeclientuserdev",
            /* serverLaunchTarget */ "forgeserveruserdev",
            "META-INF/mods.toml",
            "-Dfml.production=false",
            /* fabricCompatibleAddons */ false),

    /**
     * Stretch goal — see SPEC §11. Quilt forked Fabric's loader, so the
     * launcher shape is identical. {@code quilt.mod.json} and the
     * {@code quilt_loader.injected_interfaces} key match Quilt's
     * documented schema; a real Quilt-only consumer would surface any
     * remaining gaps.
     */
    QUILT(
            "quilt",
            "QuiltMC", "https://maven.quiltmc.org/repository/release/",
            "org.quiltmc", "quilt-loader",
            "org.quiltmc.loader.impl.launch.knot.KnotClient",
            "org.quiltmc.loader.impl.launch.knot.KnotServer",
            /* clientLaunchTarget */ null,
            /* serverLaunchTarget */ null,
            "quilt.mod.json",
            "-Dquilt.development=true",
            /* fabricCompatibleAddons */ true);

    private final String id;
    private final String repoName;
    private final String repoUrl;
    private final String launcherGroup;
    private final String launcherArtifact;
    private final String clientMainClass;
    private final String serverMainClass;
    private final String clientLaunchTarget;
    private final String serverLaunchTarget;
    private final String modManifestPath;
    private final String developmentJvmArg;
    private final boolean fabricCompatibleAddons;

    LoaderProfile(String id,
                  String repoName, String repoUrl,
                  String launcherGroup, String launcherArtifact,
                  String clientMainClass, String serverMainClass,
                  String clientLaunchTarget, String serverLaunchTarget,
                  String modManifestPath,
                  String developmentJvmArg,
                  boolean fabricCompatibleAddons) {
        this.id = id;
        this.repoName = repoName;
        this.repoUrl = repoUrl;
        this.launcherGroup = launcherGroup;
        this.launcherArtifact = launcherArtifact;
        this.clientMainClass = clientMainClass;
        this.serverMainClass = serverMainClass;
        this.clientLaunchTarget = clientLaunchTarget;
        this.serverLaunchTarget = serverLaunchTarget;
        this.modManifestPath = modManifestPath;
        this.developmentJvmArg = developmentJvmArg;
        this.fabricCompatibleAddons = fabricCompatibleAddons;
    }

    /**
     * Look up a profile by its DSL/property id ({@code "fabric"},
     * {@code "neoforge"}, {@code "forge"}, {@code "quilt"}). Throws
     * {@link IllegalArgumentException} for unknown ids with a message
     * naming the valid set so the failure is actionable from the build
     * script.
     */
    public static LoaderProfile byId(String id) {
        if (id == null) {
            throw new IllegalArgumentException("loader id must not be null");
        }
        for (LoaderProfile profile : values()) {
            if (profile.id.equals(id)) {
                return profile;
            }
        }
        StringBuilder valid = new StringBuilder();
        for (int i = 0; i < values().length; i++) {
            if (i > 0) valid.append(", ");
            valid.append(values()[i].id);
        }
        throw new IllegalArgumentException(
                "Unknown loader id '" + id + "'. Must be one of: " + valid + ".");
    }

    public String id() {
        return id;
    }

    public String repoName() {
        return repoName;
    }

    public String repoUrl() {
        return repoUrl;
    }

    public String launcherGroup() {
        return launcherGroup;
    }

    public String launcherArtifact() {
        return launcherArtifact;
    }

    /** {@code group:artifact:version} for the loader's launcher dep. */
    public String launcherCoordinate(String version) {
        return launcherGroup + ":" + launcherArtifact + ":" + version;
    }

    public String clientMainClass() {
        return clientMainClass;
    }

    public String serverMainClass() {
        return serverMainClass;
    }

    /**
     * FML launch-target name passed via {@code --launchTarget <name>} for
     * the client run config, or {@code null} for loaders whose main class
     * IS the launcher (Fabric, Quilt). NeoForge: {@code "neoforgeclientdev"}.
     * Forge: {@code "forgeclientuserdev"}.
     */
    public String clientLaunchTarget() {
        return clientLaunchTarget;
    }

    /** Server-side analog of {@link #clientLaunchTarget()}. */
    public String serverLaunchTarget() {
        return serverLaunchTarget;
    }

    public String modManifestPath() {
        return modManifestPath;
    }

    public String developmentJvmArg() {
        return developmentJvmArg;
    }

    /**
     * {@code true} when the loader honors the Fabric add-on conventions
     * (fabric-api, ModMenu, DevLogin). Fabric and Quilt return {@code true};
     * NeoForge and Forge return {@code false}.
     */
    public boolean fabricCompatibleAddons() {
        return fabricCompatibleAddons;
    }
}
