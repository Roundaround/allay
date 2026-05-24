package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.install.InstallLoaderHeadlessTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.dsl.DependencyHandler;

import java.io.File;
import java.nio.file.Path;
import java.util.Set;

/**
 * AL-047 Phase A: register {@code :installProductionLoaderClient} on
 * NeoForge / Forge subprojects. The task invokes the loader's official
 * installer headlessly into a per-Gradle-user-home cache; AL-047 Phase
 * B will rewire the compile classpath onto the install output and
 * Phase C will rewire {@code runClient} to launch via the install's
 * launch profile.
 *
 * <h2>Opt-in</h2>
 *
 * Gated behind {@link AllayProperties#useProductionInstall} (property
 * key {@code allay_use_production_install}, defaults to {@code false})
 * for the duration of AL-047's migration. While AL-046's runtime
 * pipeline stays the default, examplemod opts in with
 * {@code allay_use_production_install=true} on a per-subproject basis
 * to validate the new path. Once Phase D ships and end-to-end works on
 * all three loaders, the default flips and the flag retires.
 *
 * <h2>No-ops</h2>
 *
 * Fabric / Quilt have no installer step — fabric-loader is just a
 * launcher + a jar dep, no patched MC. The configurator returns early
 * for those loaders; AL-047 Phase C handles their runtime via the
 * existing knot/loader entry point.
 */
public final class LoaderInstallConfigurator implements Configurator {

    /**
     * Task name {@link RunConfigConfigurator}'s Phase C rewrite will
     * look up to wire its launch profile resolver. The constant lives
     * on the producer side so a refactor moving the registration
     * updates both ends automatically.
     */
    public static final String INSTALL_PRODUCTION_LOADER_CLIENT_TASK = "installProductionLoaderClient";

    /**
     * Detached-config name for the installer-jar resolve. Public so
     * AL-047 Phase B / Phase C can reference the same coord shape
     * without copying the string.
     */
    public static final String INSTALLER_CLASSIFIER = "installer";

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public LoaderInstallConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        if (!properties.useProductionInstall.get()) {
            return;
        }
        if (activeLoader != LoaderProfile.NEOFORGE && activeLoader != LoaderProfile.FORGE) {
            // Fabric / Quilt: no installer step. AL-047 Phase C resolves
            // their runtime via the launcher coord directly.
            return;
        }

        String loaderVersion = properties.resolvedLoaderVersion().get();
        String mcVersion = properties.minecraftVersion.get();
        String mcSegment = properties.loaderMcSegment.get();

        // Installer coord shape — same `<launcher-coord>:<classifier>@jar`
        // shape AL-046's userdev resolver uses, just with the
        // `installer` classifier. `launcherCoordinate` already handles
        // Forge's mc-version prefix convention.
        String installerCoord = activeLoader.launcherCoordinate(loaderVersion, mcSegment)
                + ":" + INSTALLER_CLASSIFIER + "@jar";

        DependencyHandler deps = project.getDependencies();
        Configuration installerResolver = project.getConfigurations()
                .detachedConfiguration(deps.create(installerCoord));
        installerResolver.setTransitive(false);

        Path installDir = installCacheRoot(
                project.getGradle().getGradleUserHomeDir().toPath(),
                activeLoader.id(),
                loaderVersion,
                mcVersion);

        project.getTasks().register(
                INSTALL_PRODUCTION_LOADER_CLIENT_TASK, InstallLoaderHeadlessTask.class, task -> {
                    task.getInstallerJar().fileProvider(project.provider(() -> {
                        Set<File> files = installerResolver.getFiles();
                        if (files.isEmpty()) {
                            throw new IllegalStateException(
                                    "Allay AL-047: installer-jar resolution returned no files for "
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
                });
    }

    /**
     * Per-user cache root for headless-install outputs. Sibling of
     * {@link LoaderPatchConfigurator#loaderCacheRoot(Path, String, String, String)}
     * — same {@code (loader, loaderVer, mcVer)} keying so a consumer
     * project on the same triple shares the install across builds and
     * across consumer projects on the same machine.
     */
    public static Path installCacheRoot(Path gradleUserHome, String loaderId, String loaderVer, String mcVer) {
        return gradleUserHome.resolve("caches/allay/loader-install")
                .resolve(loaderId)
                .resolve(loaderVer + "-mc" + mcVer);
    }
}
