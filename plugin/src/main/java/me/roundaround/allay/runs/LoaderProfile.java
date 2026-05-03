package me.roundaround.allay.runs;

/**
 * Catalog of every Minecraft mod loader Allay knows about (SPEC §5.16,
 * "Loader matrix" in TASKS.md). One Allay-applied project resolves to
 * exactly one entry here via {@link #byId(String)} on the {@code loader}
 * property; the resolved profile drives per-loader Maven repo selection,
 * launcher dependency coordinates, run config main classes, mod-manifest
 * format, and which optional add-on properties are honored.
 *
 * <h2>Verification status</h2>
 * <ul>
 *   <li>{@link #FABRIC} — verified end-to-end against real consumers.</li>
 *   <li>{@link #NEOFORGE}, {@link #FORGE}, {@link #QUILT} — repo URL,
 *       launcher coordinate, manifest path are accurate. <b>Run-config
 *       main classes + JVM/program args are aspirational placeholders</b>
 *       and need verification against a real consumer before
 *       {@code runClient}/{@code runServer} can be relied on for those
 *       loaders. {@link #runConfigVerified()} returns {@code false} until
 *       this work lands.</li>
 * </ul>
 */
public enum LoaderProfile {

    FABRIC(
            "fabric",
            "FabricMC", "https://maven.fabricmc.net/",
            "net.fabricmc", "fabric-loader",
            "net.fabricmc.loader.impl.launch.knot.KnotClient",
            "net.fabricmc.loader.impl.launch.knot.KnotServer",
            "fabric.mod.json",
            "-Dfabric.development=true",
            /* fabricCompatibleAddons */ true,
            /* runConfigVerified */ true),

    NEOFORGE(
            "neoforge",
            "NeoForged", "https://maven.neoforged.net/releases/",
            "net.neoforged", "neoforge",
            // TBD: real NeoForge dev-time main class. BootstrapLauncher is a placeholder
            // (it IS the launcher, but the actual launch invocation needs a
            // --launchTarget arg + FML JVM args + module-system setup that aren't
            // captured by a simple main-class string. Verify against a real NeoForge
            // consumer before relying on runClient/runServer for loader=neoforge.)
            "cpw.mods.bootstraplauncher.BootstrapLauncher",
            "cpw.mods.bootstraplauncher.BootstrapLauncher",
            "META-INF/neoforge.mods.toml",
            // FML uses its own development markers; the exact arg may differ — TBD.
            "-Dfml.development=true",
            /* fabricCompatibleAddons */ false,
            /* runConfigVerified */ false),

    FORGE(
            "forge",
            "MinecraftForge", "https://maven.minecraftforge.net/",
            "net.minecraftforge", "forge",
            // TBD: same situation as NEOFORGE — placeholder main class until a real
            // Forge consumer is wired through.
            "cpw.mods.bootstraplauncher.BootstrapLauncher",
            "cpw.mods.bootstraplauncher.BootstrapLauncher",
            "META-INF/mods.toml",
            "-Dfml.development=true",
            /* fabricCompatibleAddons */ false,
            /* runConfigVerified */ false),

    /**
     * Stretch goal — see SPEC §11. Quilt forked Fabric's loader, so the launcher
     * shape is identical. {@code quilt.mod.json} and the
     * {@code quilt_loader.injected_interfaces} key are working assumptions that
     * need verifying when a real Quilt consumer is added.
     */
    QUILT(
            "quilt",
            "QuiltMC", "https://maven.quiltmc.org/repository/release/",
            "org.quiltmc", "quilt-loader",
            "org.quiltmc.loader.impl.launch.knot.KnotClient",
            "org.quiltmc.loader.impl.launch.knot.KnotServer",
            "quilt.mod.json",
            "-Dquilt.development=true",
            /* fabricCompatibleAddons */ true,
            /* runConfigVerified */ false);

    private final String id;
    private final String repoName;
    private final String repoUrl;
    private final String launcherGroup;
    private final String launcherArtifact;
    private final String clientMainClass;
    private final String serverMainClass;
    private final String modManifestPath;
    private final String developmentJvmArg;
    private final boolean fabricCompatibleAddons;
    private final boolean runConfigVerified;

    LoaderProfile(String id,
                  String repoName, String repoUrl,
                  String launcherGroup, String launcherArtifact,
                  String clientMainClass, String serverMainClass,
                  String modManifestPath,
                  String developmentJvmArg,
                  boolean fabricCompatibleAddons,
                  boolean runConfigVerified) {
        this.id = id;
        this.repoName = repoName;
        this.repoUrl = repoUrl;
        this.launcherGroup = launcherGroup;
        this.launcherArtifact = launcherArtifact;
        this.clientMainClass = clientMainClass;
        this.serverMainClass = serverMainClass;
        this.modManifestPath = modManifestPath;
        this.developmentJvmArg = developmentJvmArg;
        this.fabricCompatibleAddons = fabricCompatibleAddons;
        this.runConfigVerified = runConfigVerified;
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

    /**
     * {@code true} when the {@link #clientMainClass()} / {@link #serverMainClass()} /
     * {@link #developmentJvmArg()} values have been validated against a
     * real consumer of this loader. {@code false} for NEOFORGE/FORGE/QUILT
     * until that work lands; calling code should refuse to register
     * {@code runClient}/{@code runServer} or warn loudly when this is false.
     */
    public boolean runConfigVerified() {
        return runConfigVerified;
    }
}
