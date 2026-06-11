package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.install.InstallLoaderHeadlessTask;
import me.roundaround.allay.install.ParseLaunchProfileTask;
import me.roundaround.allay.install.ParseServerArgsTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.tasks.TaskProvider;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Registers the production-install runtime pipeline:
 *
 * <ul>
 *   <li>{@code :installProductionLoaderClient} — invokes the loader's
 *       official installer headlessly into the per-Gradle-user-home
 *       cache.</li>
 *   <li>{@code :parseLaunchProfile} — reads the install's launch profile
 *       JSON + its {@code inheritsFrom} chain into a flat manifest +
 *       classpath text file that compile + runtime wiring consume.</li>
 * </ul>
 *
 * Supports NeoForge, Forge, and Fabric (each loader has its own installer
 * CLI surface — built per-loader in {@link #buildInstallArgs}).
 */
public final class LoaderInstallConfigurator implements Configurator {

    /**
     * Task name {@link RunConfigConfigurator} looks up to wire its
     * launch profile resolver.
     */
    public static final String INSTALL_PRODUCTION_LOADER_CLIENT_TASK = "installProductionLoaderClient";

    /**
     * Task name compile + runtime wiring looks up to retrieve the
     * parsed manifest + classpath list.
     */
    public static final String PARSE_LAUNCH_PROFILE_TASK = "parseLaunchProfile";

    /**
     * Task name {@link RunConfigConfigurator} looks up to install the
     * dedicated server (NeoForge / Forge {@code --installServer}). Fabric
     * needs no server install — its {@code runServer} runs against the raw
     * vanilla server jar.
     */
    public static final String INSTALL_PRODUCTION_LOADER_SERVER_TASK = "installProductionLoaderServer";

    /**
     * Task name the {@code runServer} wiring looks up to retrieve the parsed
     * server launch argfile (NeoForge / Forge only).
     */
    public static final String PARSE_SERVER_ARGS_TASK = "parseServerArgs";

    /**
     * Maven classifier used to resolve NeoForge / Forge installer jars.
     * Fabric publishes its installer at the base coord (no classifier).
     */
    public static final String INSTALLER_CLASSIFIER = "installer";

    /**
     * Fabric installer version. Pinned to a known-good release; bump
     * when a newer one is needed. Fabric's installer is forward + back
     * compatible with the loader versions that ship around the same
     * time, so this rarely needs updating.
     */
    public static final String FABRIC_INSTALLER_VERSION = "1.0.2";

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public LoaderInstallConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        String loaderVersion = properties.resolvedLoaderVersion().get();
        String mcVersion = properties.minecraftVersion.get();
        String mcSegment = properties.minecraftVersion.get();

        String installerCoord = installerCoordinate(activeLoader, loaderVersion, mcSegment);

        DependencyHandler deps = project.getDependencies();
        Configuration installerResolver = project.getConfigurations()
                .detachedConfiguration(deps.create(installerCoord));
        installerResolver.setTransitive(false);

        Path installDir = installCacheRoot(
                project.getGradle().getGradleUserHomeDir().toPath(),
                activeLoader.id(),
                loaderVersion,
                mcVersion);

        TaskProvider<InstallLoaderHeadlessTask> installTask = project.getTasks().register(
                INSTALL_PRODUCTION_LOADER_CLIENT_TASK, InstallLoaderHeadlessTask.class, task -> {
                    task.getInstallerJar().fileProvider(project.provider(() -> {
                        Set<File> files = installerResolver.getFiles();
                        if (files.isEmpty()) {
                            throw new IllegalStateException(
                                    "Allay: installer-jar resolution returned no files for "
                                            + installerCoord + " — check loader_version + the "
                                            + "loader's official Maven repo registration in "
                                            + "CompilationConfigurator.");
                        }
                        return files.iterator().next();
                    }));
                    task.getLoaderDisplayName().set(activeLoader.pascalCaseName());
                    task.getLoaderVersion().set(loaderVersion);
                    task.getMinecraftVersion().set(mcVersion);
                    task.getInstallDirectory().set(installDir.toFile());
                    task.getInstallArgs().set(buildInstallArgs(
                            activeLoader, installDir, mcVersion, loaderVersion));
                });

        String profileId = launchProfileId(activeLoader, loaderVersion, mcSegment, mcVersion);
        File parseOutDir = new File(project.getProjectDir(), ".gradle/allay/install");
        project.getTasks().register(
                PARSE_LAUNCH_PROFILE_TASK, ParseLaunchProfileTask.class, task -> {
                    task.dependsOn(installTask);
                    task.getInstallDirectory().set(installDir.toFile());
                    task.getLoaderProfileId().set(profileId);
                    task.getManifestFile().fileValue(new File(parseOutDir, "launch-profile.json"));
                    task.getClasspathFile().fileValue(new File(parseOutDir, "launch-classpath.txt"));
                });

        // Dedicated-server install track (NeoForge / Forge only). The server
        // installer writes a self-contained launch argfile + a client-stripped
        // patched MC jar into a sibling cache dir; parseServerArgs turns the
        // argfile into the same manifest/classpath shape the client path uses.
        // Fabric runs its server straight off the vanilla server jar (no install).
        if (activeLoader == LoaderProfile.NEOFORGE || activeLoader == LoaderProfile.FORGE) {
            Path serverInstallDir = serverInstallCacheRoot(
                    project.getGradle().getGradleUserHomeDir().toPath(),
                    activeLoader.id(), loaderVersion, mcVersion);
            TaskProvider<InstallLoaderHeadlessTask> serverInstallTask = project.getTasks().register(
                    INSTALL_PRODUCTION_LOADER_SERVER_TASK, InstallLoaderHeadlessTask.class, task -> {
                        task.getInstallerJar().fileProvider(project.provider(() -> {
                            Set<File> files = installerResolver.getFiles();
                            if (files.isEmpty()) {
                                throw new IllegalStateException(
                                        "Allay: installer-jar resolution returned no files for "
                                                + installerCoord + " (server install).");
                            }
                            return files.iterator().next();
                        }));
                        task.getLoaderDisplayName().set(activeLoader.pascalCaseName());
                        task.getLoaderVersion().set(loaderVersion);
                        task.getMinecraftVersion().set(mcVersion);
                        task.getInstallDirectory().set(serverInstallDir.toFile());
                        task.getServerInstall().set(true);
                        task.getInstallArgs().set(List.of(
                                "--installServer", serverInstallDir.toAbsolutePath().toString()));
                    });

            String argfileRel = serverArgfileRelativePath(activeLoader, loaderVersion, mcSegment);
            project.getTasks().register(
                    PARSE_SERVER_ARGS_TASK, ParseServerArgsTask.class, task -> {
                        task.dependsOn(serverInstallTask);
                        task.getInstallDirectory().set(serverInstallDir.toFile());
                        task.getArgfileRelativePath().set(argfileRel);
                        task.getManifestFile().fileValue(
                                new File(parseOutDir, "server-launch-profile.json"));
                        task.getClasspathFile().fileValue(
                                new File(parseOutDir, "server-launch-classpath.txt"));
                    });
        }
    }

    /**
     * Per-user cache root for the dedicated-server install — a sibling of
     * {@link #installCacheRoot} suffixed {@code -server} so the client and
     * server install trees coexist for the same {@code (loader, loaderVer,
     * mcVer)} triple.
     */
    public static Path serverInstallCacheRoot(
            Path gradleUserHome, String loaderId, String loaderVer, String mcVer) {
        return gradleUserHome.resolve("caches/allay/loader-install")
                .resolve(loaderId)
                .resolve(loaderVer + "-mc" + mcVer + "-server");
    }

    /**
     * Install-relative path to the loader's {@code --installServer} launch
     * argfile ({@code unix_args.txt}).
     *
     * <ul>
     *   <li>NeoForge: {@code libraries/net/neoforged/neoforge/<loaderVer>/unix_args.txt}.</li>
     *   <li>Forge: {@code libraries/net/minecraftforge/forge/<mcSegment>-<loaderVer>/unix_args.txt}.</li>
     * </ul>
     */
    public static String serverArgfileRelativePath(
            LoaderProfile loader, String loaderVersion, String mcSegment) {
        return switch (loader) {
            case NEOFORGE -> "libraries/net/neoforged/neoforge/"
                    + loaderVersion + "/unix_args.txt";
            case FORGE -> "libraries/net/minecraftforge/forge/"
                    + mcSegment + "-" + loaderVersion + "/unix_args.txt";
            case FABRIC -> throw new IllegalArgumentException(
                    "Fabric has no server launch argfile (runs against vanilla server.jar).");
        };
    }

    /**
     * Per-loader Maven coordinate for the installer artifact.
     * NeoForge / Forge re-use the launcher coord with the
     * {@code :installer} classifier; Fabric publishes a separate
     * {@code net.fabricmc:fabric-installer} artifact whose version
     * is independent of {@code loader_version}.
     */
    private static String installerCoordinate(
            LoaderProfile loader, String loaderVersion, String mcSegment) {
        return switch (loader) {
            case NEOFORGE, FORGE -> loader.launcherCoordinate(loaderVersion, mcSegment)
                    + ":" + INSTALLER_CLASSIFIER + "@jar";
            case FABRIC -> "net.fabricmc:fabric-installer:" + FABRIC_INSTALLER_VERSION;
        };
    }

    /**
     * Per-loader installer CLI arg list. NeoForge / Forge:
     * {@code [--installClient, <dir>]}. Fabric: subcommand-style
     * {@code [client, -dir, <dir>, -mcversion, <v>, -loader, <v>, -noprofile]}.
     * {@code -noprofile} tells Fabric's installer to skip writing to
     * {@code launcher_profiles.json} so we don't depend on the stub
     * the NeoForge / Forge path pre-seeds.
     */
    private static List<String> buildInstallArgs(
            LoaderProfile loader, Path installDir, String mcVersion, String loaderVersion) {
        String dir = installDir.toAbsolutePath().toString();
        return switch (loader) {
            // `--installClient` (camelCase) is accepted by both NeoForge's
            // SimpleInstaller and Forge's older fork. Same arg list for
            // both.
            case NEOFORGE, FORGE -> List.of("--installClient", dir);
            case FABRIC -> List.of(
                    "client",
                    "-dir", dir,
                    "-mcversion", mcVersion,
                    "-loader", loaderVersion,
                    "-noprofile");
        };
    }

    /**
     * Per-user cache root for headless-install outputs. Same
     * {@code (loader, loaderVer, mcVer)} keying as
     * {@link LoaderPatchConfigurator#loaderCacheRoot(Path, String, String, String)}
     * so consumer projects on the same triple share the install
     * across builds.
     */
    public static Path installCacheRoot(Path gradleUserHome, String loaderId, String loaderVer, String mcVer) {
        return gradleUserHome.resolve("caches/allay/loader-install")
                .resolve(loaderId)
                .resolve(loaderVer + "-mc" + mcVer);
    }

    /**
     * Convention for the launch profile id the installer writes —
     * the subdirectory name under {@code <install>/versions/}.
     *
     * <ul>
     *   <li>NeoForge: {@code neoforge-<loaderVersion>}.</li>
     *   <li>Forge: {@code <mcSegment>-forge-<loaderVersion>}.</li>
     *   <li>Fabric: {@code fabric-loader-<loaderVersion>-<mcVersion>}.</li>
     * </ul>
     */
    public static String launchProfileId(
            LoaderProfile loader, String loaderVersion, String mcSegment, String mcVersion) {
        return switch (loader) {
            case NEOFORGE -> "neoforge-" + loaderVersion;
            case FORGE -> mcSegment + "-forge-" + loaderVersion;
            case FABRIC -> "fabric-loader-" + loaderVersion + "-" + mcVersion;
        };
    }

    /**
     * Whether the loader's installer produces a patched Minecraft jar
     * inside the install tree. True for NeoForge / Forge (binpatch
     * pipelines); false for Fabric (no jar patching — runs against the
     * raw Mojang client jar at launch time). Callers that key off the
     * patched jar's location (e.g. {@link PatchGameJarConfigurator})
     * use this to fall back to the raw client jar when no patched jar
     * is produced.
     */
    public static boolean installProducesPatchedMinecraftJar(LoaderProfile loader) {
        return loader == LoaderProfile.NEOFORGE || loader == LoaderProfile.FORGE;
    }

    /**
     * Relative path (under the install directory) to the loader's
     * universal jar — the core jar containing the loader's public
     * API classes (event bus, registries, common types). Per-loader
     * convention mirrors {@link #patchedMinecraftJarRelativePath}.
     */
    public static String loaderUniversalJarRelativePath(
            LoaderProfile loader, String loaderVersion, String mcSegment) {
        return switch (loader) {
            case NEOFORGE -> "libraries/net/neoforged/neoforge/"
                    + loaderVersion + "/neoforge-" + loaderVersion + "-universal.jar";
            case FORGE -> {
                String launcherCoord = mcSegment + "-" + loaderVersion;
                yield "libraries/net/minecraftforge/forge/" + launcherCoord
                        + "/forge-" + launcherCoord + "-universal.jar";
            }
            default -> throw new IllegalArgumentException(
                    "Loader universal jar path only defined for NeoForge / Forge; got " + loader);
        };
    }

    /**
     * Relative path (under the install directory) to the loader's
     * patched-MC jar. Per-loader convention:
     *
     * <ul>
     *   <li>NeoForge: {@code libraries/net/neoforged/minecraft-client-patched/<loaderVer>/minecraft-client-patched-<loaderVer>.jar}.
     *       Produced by the installer's {@code PROCESS_MINECRAFT_JAR}
     *       step (LZMA binpatcher) and discovered at runtime by FML
     *       through {@code -DlibraryDirectory=...}, not via the launch
     *       profile's libraries list.</li>
     *   <li>Forge: {@code libraries/net/minecraftforge/forge/<launcherCoord>/forge-<launcherCoord>-client.jar}.
     *       Named explicitly in the launch profile as
     *       {@code net.minecraftforge:forge:V:client}.</li>
     * </ul>
     */
    public static String patchedMinecraftJarRelativePath(
            LoaderProfile loader, String loaderVersion, String mcSegment) {
        return switch (loader) {
            case NEOFORGE -> "libraries/net/neoforged/minecraft-client-patched/"
                    + loaderVersion + "/minecraft-client-patched-" + loaderVersion + ".jar";
            case FORGE -> {
                String launcherCoord = mcSegment + "-" + loaderVersion;
                yield "libraries/net/minecraftforge/forge/" + launcherCoord
                        + "/forge-" + launcherCoord + "-client.jar";
            }
            default -> throw new IllegalArgumentException(
                    "Patched MC jar path only defined for NeoForge / Forge; got " + loader);
        };
    }
}
