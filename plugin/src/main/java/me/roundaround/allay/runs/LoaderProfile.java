package me.roundaround.allay.runs;

/**
 * Catalog of every Minecraft mod loader Allay supports. One Allay-applied project resolves to
 * exactly one entry here via {@link #byId(String)} on the {@code loader}
 * property; the resolved profile drives per-loader Maven repo selection,
 * launcher dependency coordinates, run-config main classes + program
 * args, mod-manifest format, and which optional add-on properties are
 * honored.
 *
 * <h2>Per-loader run-config layout</h2>
 *
 * Fabric exposes a simple "main class is the entry point" launcher:
 * {@link #clientMainClass()} / {@link #serverMainClass()} get launched
 * directly, no extra bootstrap arguments needed. The dev marker is a
 * single {@code -D...=true} system property ({@link #developmentJvmArg()}).
 *
 * <p>NeoForge 26.1+ uses {@code net.neoforged.fml.startup.Client} /
 * {@code net.neoforged.fml.startup.Server} as the JVM entry point — a
 * direct FML startup class that handles the modular-layer dance
 * internally. The pre-26.1 {@code BootstrapLauncher} chain is no longer
 * the JVM main and isn't even on {@code runtimeClasspath} anymore. The
 * run-config layout (program args, JVM args, system properties, env vars)
 * is published in the userdev artifact's {@code config.json}
 * {@code runs.{client,server}} block; {@link #clientMainClass()} /
 * {@link #serverMainClass()} are FALLBACK values used when userdev parsing
 * fails, and {@link #clientLaunchTarget()} / {@link #serverLaunchTarget()}
 * return {@code null} for NeoForge (the {@code --launchTarget} arg is a
 * {@code BootstrapLauncher}-ism that {@code fml.startup.Client} doesn't
 * accept). Forge currently still uses {@code BootstrapLauncher} +
 * {@code --launchTarget} since its 26.1 userdev shape hasn't been
 * verified end-to-end. The dev marker still flows through
 * {@link #developmentJvmArg()}.
 *
 * <p>All three loaders are first-class for the manifest-patching, source-
 * manifest-updating, library-bundling, and mod-hosting-publishing paths.
 */
public enum LoaderProfile {

    FABRIC(
            "fabric",
            "Fabric",
            "FabricMC", "https://maven.fabricmc.net/",
            "net.fabricmc", "fabric-loader",
            "net.fabricmc.loader.impl.launch.knot.KnotClient",
            "net.fabricmc.loader.impl.launch.knot.KnotServer",
            /* clientLaunchTarget */ null,
            /* serverLaunchTarget */ null,
            "fabric.mod.json",
            "-Dfabric.development=true",
            /* fabricCompatibleAddons */ true,
            /* prefixVersionWithMinecraftVersion */ false,
            /* launcherClassifier */ null),

    NEOFORGE(
            "neoforge",
            // Note the F capitalization: "NeoForge" is the brand spelling.
            // Used as a prefix on the generated per-loader Constants class
            // Human-friendly form is canonical here.
            "NeoForge",
            "NeoForged", "https://maven.neoforged.net/releases/",
            "net.neoforged", "neoforge",
            // NeoForge 26.1+ replaced cpw.mods.bootstraplauncher.BootstrapLauncher
            // with these direct FML startup classes. The bootstraplauncher chain
            // is still used internally — fml.startup.Client does the modular-layer
            // dance itself — but it's no longer the JVM main, and isn't even on
            // runtimeClasspath anymore. These are FALLBACK values that the run-
            // config code uses when the userdev config.json is unavailable
            // (functional tests, network-offline builds); when userdev parses
            // cleanly, runs.client.main / runs.server.main wins.
            "net.neoforged.fml.startup.Client",
            "net.neoforged.fml.startup.Server",
            // --launchTarget is a BootstrapLauncher arg; fml.startup.Client doesn't
            // accept it. Setting these to null means RunConfigConfigurator skips
            // the prefix the same way it does for Fabric. The userdev runs
            // block is the source of truth for the actual startup args.
            /* clientLaunchTarget */ null,
            /* serverLaunchTarget */ null,
            "META-INF/neoforge.mods.toml",
            "-Dfml.production=false",
            /* fabricCompatibleAddons */ false,
            // NeoForge's published version string already encodes the MC
            // version (e.g. 26.1.X.Y), so loader_version goes into the coord
            // verbatim without an extra prefix.
            /* prefixVersionWithMinecraftVersion */ false,
            // NeoForge's default classifier (no classifier suffix) is the
            // universal jar containing the FML+platform classes, so compile
            // deps don't need to thread one through.
            /* launcherClassifier */ null),

    FORGE(
            "forge",
            "Forge",
            "MinecraftForge", "https://maven.minecraftforge.net/",
            "net.minecraftforge", "forge",
            "cpw.mods.bootstraplauncher.BootstrapLauncher",
            "cpw.mods.bootstraplauncher.BootstrapLauncher",
            /* clientLaunchTarget */ "forgeclientuserdev",
            /* serverLaunchTarget */ "forgeserveruserdev",
            "META-INF/mods.toml",
            "-Dfml.production=false",
            /* fabricCompatibleAddons */ false,
            // Forge's maven coord uses the {mc}-{forge} convention
            // (net.minecraftforge:forge:26.1-62.0.9), so the rendered
            // launcher coordinate prefixes minecraft_version. Consumers
            // therefore set loader_version to the plain forge component
            // (e.g. 62.0.9) and this profile reconstructs the full coord.
            /* prefixVersionWithMinecraftVersion */ true,
            // Forge publishes its launcher artifact's POM with
            // <packaging>pom</packaging> and no <dependencies> — the actual
            // Forge classes (net.minecraftforge.event.*, .client.event.*,
            // .fml.event.lifecycle.*, .common.MinecraftForge, etc.) live at
            // the `:universal` classifier. Without threading the classifier
            // through, every compile against a Forge-event API fails with
            // "package net.minecraftforge.event does not exist". The
            // sibling `:userdev` classifier (with config.json's
            // {libraries, runs, ...} block) is handled separately by
            // CompilationConfigurator#addNeoForgeForgeUserdevLibraries and
            // RunConfigConfigurator#resolveUserdevRuns; those callers keep
            // using the base coord and append their own classifier.
            /* launcherClassifier */ "universal");

    private final String id;
    private final String pascalCaseName;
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
    private final boolean prefixVersionWithMinecraftVersion;
    private final String launcherClassifier;

    LoaderProfile(String id,
                  String pascalCaseName,
                  String repoName, String repoUrl,
                  String launcherGroup, String launcherArtifact,
                  String clientMainClass, String serverMainClass,
                  String clientLaunchTarget, String serverLaunchTarget,
                  String modManifestPath,
                  String developmentJvmArg,
                  boolean fabricCompatibleAddons,
                  boolean prefixVersionWithMinecraftVersion,
                  String launcherClassifier) {
        this.id = id;
        this.pascalCaseName = pascalCaseName;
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
        this.prefixVersionWithMinecraftVersion = prefixVersionWithMinecraftVersion;
        this.launcherClassifier = launcherClassifier;
    }

    /**
     * Look up a profile by its DSL/property id ({@code "fabric"},
     * {@code "neoforge"}, {@code "forge"}). Throws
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

    /**
     * Which decompile profile this loader needs. All three decompile a
     * merged client+server jar; the profile picks the merge tool +
     * Vineflower config. NeoForge → NEOFORM (vineflower-plugins pack for
     * unfinal-params + {@code @OnlyIn} over installertools' joined jar).
     * Fabric → FABRIC (plain Vineflower over its own stitch-merged jar).
     * Forge → VANILLA (plain Vineflower over installertools' joined jar) —
     * Forge's MCP config declares plain Vineflower with no plugin pack, and
     * its patches carry {@code final} params with no {@code @OnlyIn} in
     * context lines, which plain Vineflower over the joined jar reproduces.
     */
    public DecompileProfile decompileProfile() {
        return switch (this) {
            case NEOFORGE -> DecompileProfile.NEOFORM;
            // Fabric decompiles its OWN stitch-merged jar (client+server with
            // @Environment, matching Fabric Loom) with plain Vineflower — never
            // the NeoForge installertools merge. Forge stays on VANILLA (plain
            // Vineflower over installertools' joined jar; its patch context lines
            // carry `final` params and no @OnlyIn — the plugin pack would break
            // both).
            case FABRIC -> DecompileProfile.FABRIC;
            case FORGE -> DecompileProfile.VANILLA;
        };
    }

    public enum DecompileProfile {
        NEOFORM("neoform", "Neoform"),
        VANILLA("vanilla", "Vanilla"),
        FABRIC("fabric", "Fabric");

        private final String id;
        private final String pascalCase;

        DecompileProfile(String id, String pascalCase) {
            this.id = id;
            this.pascalCase = pascalCase;
        }

        public String id() { return id; }
        public String pascalCase() { return pascalCase; }
    }

    /**
     * Human-friendly PascalCase form of the loader name, used as a prefix
     * on the generated per-loader {@code Constants} class. Mapping: {@code fabric} → {@code "Fabric"},
     * {@code neoforge} → {@code "NeoForge"} (note the brand F),
     * {@code forge} → {@code "Forge"}. Owned here so the human
     * capitalization stays canonical — in particular, NeoForge's mid-
     * string F is too brittle to derive from {@link #id()}
     * programmatically.
     */
    public String pascalCaseName() {
        return pascalCaseName;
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

    /**
     * {@code group:artifact:V} for the loader's launcher dep, where
     * {@code V} is the {@code loader_version} input — except for loaders
     * whose maven coord requires the MC version to be embedded
     * ({@link #prefixVersionWithMinecraftVersion}), in which case
     * {@code V} becomes {@code {minecraftVersion}-{version}}. Forge is
     * the one such loader today: the published artifact is
     * {@code net.minecraftforge:forge:26.1-62.0.9}, even though the
     * Forge component alone is {@code 62.0.9}. Consumers always supply
     * the Forge component as {@code loader_version}; this method
     * reconstructs the full coord.
     */
    public String launcherCoordinate(String version, String minecraftVersion) {
        String effectiveVersion = prefixVersionWithMinecraftVersion
                ? minecraftVersion + "-" + version
                : version;
        return launcherGroup + ":" + launcherArtifact + ":" + effectiveVersion;
    }

    /**
     * {@code true} when the loader's published maven coord requires the
     * MC version to be embedded in the artifact version string (Forge's
     * {@code 26.1-62.0.9} convention). Drives the formatting in
     * {@link #launcherCoordinate(String, String)}; exposed so callers
     * with their own coord-rendering paths can match the same rule.
     */
    public boolean prefixVersionWithMinecraftVersion() {
        return prefixVersionWithMinecraftVersion;
    }

    /**
     * Maven classifier that names the launcher artifact carrying the
     * loader's compile-time platform classes (FML, the event surface,
     * etc.), or {@code null} when the default classifier already
     * resolves to that jar.
     *
     * <p>NeoForge: returns {@code null} because
     * {@code net.neoforged:neoforge:V}'s default classifier IS the
     * universal jar.
     *
     * <p>Forge: returns {@code "universal"} because
     * {@code net.minecraftforge:forge:V}'s POM has
     * {@code <packaging>pom</packaging>} with no {@code <dependencies>}
     * — the real Forge classes ship at the {@code :universal}
     * classifier.
     *
     * <p>Fabric: returns {@code null} — there's no "loader-classes JAR"
     * concept; the launcher coord is just fabric-loader itself, and the
     * rest of the compile-time API ships inside that jar's
     * {@code fabric-installer.json} (read by
     * {@code CompilationConfigurator.addFabricInstallerLibraries}).
     *
     * <p>Only {@code CompilationConfigurator.addLauncherDependency}
     * threads this onto the compile coord. Callers that build derived
     * coords (the {@code :userdev@jar} pull, the {@code :sources@jar}
     * pull) keep using {@link #launcherCoordinate(String, String)} and
     * append their own classifier.
     */
    public String launcherClassifier() {
        return launcherClassifier;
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
     * IS the launcher (Fabric) or whose 26.1+ entry point doesn't accept
     * the arg (NeoForge). Forge currently returns
     * {@code "forgeclientuserdev"} pending verification of its 26.1
     * userdev shape.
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

    /**
     * Conventional path for the loader's native class-tweaking file,
     * relative to the JAR root. This is the OUTPUT path — the file Allay
     * generates for the loader to consume at runtime. The CONSUMER-side
     * source file is always {@code {modId}.classtweaker} regardless of
     * loader (Class Tweaker format is the universal source); Allay either
     * passes it through verbatim
     * (Fabric) or translates it to AT (NeoForge / Forge).
     *
     * <ul>
     *   <li>Fabric: {@code {modId}.classtweaker} at the JAR root. Source
     *       and output paths are the same — Allay copies the file
     *       through. The modId prefix lets multiple Fabric mods coexist
     *       in a dev environment without filename collisions; runtime
     *       discovery is via the per-mod {@code accessWidener} field in
     *       fabric.mod.json (Fabric kept the JSON field name for
     *       backwards compatibility after renaming the file format).</li>
     *   <li>NeoForge / Forge: {@code META-INF/accesstransformer.cfg} —
     *       fixed filename, discovered via the
     *       {@code [[accessTransformers]]} array in the TOML manifest.
     *       Source AND output differ: the consumer authors
     *       {@code {modId}.classtweaker}; Allay translates to the AT
     *       file at this path.</li>
     * </ul>
     *
     * <p>{@code modId} is consumed by the Fabric path and ignored by
     * NeoForge / Forge (whose path is constant).
     */
    public String accessTransformsPath(String modId) {
        return switch (this) {
            case FABRIC -> modId + ".classtweaker";
            case NEOFORGE, FORGE -> "META-INF/accesstransformer.cfg";
        };
    }

    public String developmentJvmArg() {
        return developmentJvmArg;
    }

    /**
     * {@code true} when the loader honors the Fabric add-on conventions
     * (fabric-api, ModMenu, DevLogin). Fabric returns {@code true};
     * NeoForge and Forge return {@code false}.
     */
    public boolean fabricCompatibleAddons() {
        return fabricCompatibleAddons;
    }
}
