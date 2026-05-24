package me.roundaround.allay.install;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;

import javax.inject.Inject;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * AL-047 Phase A: invoke a NeoForge / Forge production installer
 * headlessly to populate a Mojang-launcher-shaped install tree under
 * Allay's per-user cache. The resulting directory is what AL-047
 * Phase B (compile classpath) and Phase C (runClient via production
 * launch profile) consume.
 *
 * <h2>What the installer does</h2>
 *
 * Both loaders publish an installer jar — {@code net.neoforged:neoforge
 * :<ver>:installer@jar} for NeoForge and
 * {@code net.minecraftforge:forge:<ver>:installer@jar} for Forge — that
 * resolves Mojang's client jar, downloads every transitive library, and
 * writes the loader's launch profile JSON + the patched MC jars into a
 * standard Mojang-launcher directory layout:
 *
 * <pre>
 * &lt;installDir&gt;/
 *   versions/&lt;profileId&gt;/&lt;profileId&gt;.json   # launch profile (mainClass, libraries, args)
 *   versions/&lt;profileId&gt;/&lt;profileId&gt;.jar    # patched MC binary
 *   libraries/&lt;group&gt;/&lt;artifact&gt;/&lt;ver&gt;/...  # the loader + its deps
 * </pre>
 *
 * Both installers historically share the same main class
 * ({@code net.minecraftforge.installer.SimpleInstaller}, fork lineage)
 * and the same CLI surface: {@code --install-client &lt;dir&gt;} +
 * {@code --install-server &lt;dir&gt;}, each accepting an optional target
 * dir that defaults to the user's launcher install. Allay always passes
 * a dir under the per-Gradle-user-home cache so the real launcher
 * install stays untouched.
 *
 * <h2>Caching</h2>
 *
 * Output dir lives at
 * {@code <gradleUserHome>/caches/allay/loader-install/<loader>/<loaderVer>-mc<mcVer>/}
 * — keyed the same way AL-046's
 * {@link me.roundaround.allay.config.LoaderPatchConfigurator#loaderCacheRoot}
 * keys its outputs, so multiple consumer projects on the same triple
 * share one install. Gradle's standard incremental-task semantics handle
 * UP-TO-DATE detection via the {@code installerJar} hash + the output
 * dir's existence; a stale install dir from a prior run gets the marker
 * deleted at the top of the action so the installer re-runs cleanly
 * rather than tripping its own "already installed" guard.
 *
 * <h2>Headless invocation</h2>
 *
 * {@code -Djava.awt.headless=true} forces the installer's
 * {@code GraphicsEnvironment.isHeadless()} probe to true, suppressing
 * the Swing GUI fallback that fires when no CLI action is supplied.
 * Passing {@code --install-client &lt;dir&gt;} explicitly would already
 * skip the fallback but the headless property is cheap insurance for
 * any future installer-version that changes the probe order.
 */
public abstract class InstallLoaderHeadlessTask extends DefaultTask {

    /**
     * Marker filename Allay writes inside the install dir on success.
     * Presence indicates a complete prior run; absence forces a clean
     * re-install. The installer doesn't write a comparable marker (its
     * own {@code installer.log} is partial-state on a failed run).
     */
    public static final String INSTALL_MARKER = ".allay-install-complete";

    public InstallLoaderHeadlessTask() {
        setGroup("Allay");
        setDescription(
                "Invoke a NeoForge / Forge production installer headlessly to populate a "
                        + "Mojang-launcher-shaped install tree under "
                        + "<gradleUserHome>/caches/allay/loader-install/. AL-047 Phase A.");
    }

    /**
     * The resolved {@code *-installer.jar} for the active loader. Same
     * shape AL-046's userdev resolvers use — a detached
     * {@code transitive=false} configuration carrying
     * {@code <launcher-coord>:installer@jar}. {@code @Classpath} (rather
     * than {@code @InputFile}) so Gradle hashes the jar's contents
     * rather than its absolute path; the per-user cache makes the
     * absolute path stable for one machine but it differs across
     * machines, and CI mustn't invalidate when the path moves.
     */
    @Classpath
    public abstract RegularFileProperty getInstallerJar();

    /**
     * Loader display name for log lines and error messages
     * ({@code "NeoForge"} / {@code "Forge"}). {@code @Input} so it
     * participates in the task's cache key — a Forge install tree
     * with a NeoForge label would be a real bug to surface, even
     * though the install dir path already keys on loader id.
     */
    @Input
    public abstract Property<String> getLoaderDisplayName();

    /**
     * Loader version string for log lines and the marker payload. Not
     * passed to the installer (the installer reads its own version
     * from its embedded {@code install_profile.json}).
     */
    @Input
    public abstract Property<String> getLoaderVersion();

    /**
     * Minecraft version string for log lines and the marker payload.
     * Same reasoning as {@link #getLoaderVersion()}.
     */
    @Input
    public abstract Property<String> getMinecraftVersion();

    /**
     * Optional extra JVM args appended to the installer invocation.
     * {@code -Djava.awt.headless=true} is always prepended; this
     * property lets a maintainer add e.g. {@code -Dhttp.proxyHost=...}
     * without forking the task. Defaults to empty.
     */
    @Input
    public abstract ListProperty<String> getAdditionalJvmArgs();

    @OutputDirectory
    public abstract DirectoryProperty getInstallDirectory();

    @Inject
    public abstract ExecOperations getExecOperations();

    @TaskAction
    public void install() throws IOException {
        Path installDir = getInstallDirectory().get().getAsFile().toPath();
        Path installerJar = getInstallerJar().get().getAsFile().toPath();
        String loaderName = getLoaderDisplayName().get();
        String loaderVer = getLoaderVersion().get();
        String mcVer = getMinecraftVersion().get();

        // Wipe any prior marker before re-running so a partial install
        // from a failed previous attempt doesn't masquerade as complete.
        // Re-creating the dir is fine — the installer reuses an
        // existing dir.
        Files.createDirectories(installDir);
        Path marker = installDir.resolve(INSTALL_MARKER);
        Files.deleteIfExists(marker);

        // Both installers refuse to run with "There is no minecraft
        // launcher profile in <dir>, you need to run the launcher
        // first!" unless a launcher_profiles.json stub exists. Stub
        // contents don't matter (the installer appends its own
        // profile entry); just needs to be a valid JSON object the
        // installer can read + write.
        Path launcherProfiles = installDir.resolve("launcher_profiles.json");
        if (!Files.exists(launcherProfiles)) {
            Files.writeString(launcherProfiles,
                    "{\"profiles\":{},\"settings\":{},\"version\":3}");
        }

        String mainClass = resolveMainClass(installerJar);

        List<String> jvmArgs = new ArrayList<>();
        jvmArgs.add("-Djava.awt.headless=true");
        jvmArgs.addAll(getAdditionalJvmArgs().getOrElse(List.of()));

        // `--installClient` (camelCase) is accepted by both NeoForge's
        // SimpleInstaller (`acceptsAll(installClient, install-client)`)
        // and Forge's older fork (only `--installClient`). Use the
        // camelCase form so the same invocation works for both.
        List<String> args = List.of(
                "--installClient",
                installDir.toAbsolutePath().toString());

        getLogger().lifecycle(
                "Allay AL-047: installing {} {} (MC {}) into {}",
                loaderName, loaderVer, mcVer, installDir);

        Path logFile = installDir.resolve("allay-install.log");
        try (OutputStream logStream = Files.newOutputStream(logFile)) {
            getExecOperations().javaexec(spec -> {
                spec.classpath(installerJar);
                spec.getMainClass().set(mainClass);
                spec.jvmArgs(jvmArgs);
                spec.args(args);
                // workingDir = installDir so the installer's own
                // `installer.log` (which it writes to cwd) lands inside
                // the cache rather than polluting the consumer project.
                spec.workingDir(installDir.toFile());
                spec.setStandardOutput(logStream);
                spec.setErrorOutput(logStream);
            });
        }

        // Probe a few canonical install-tree files to confirm the
        // installer didn't bail silently. Mojang-launcher layout: any
        // successful install populates `versions/` and `libraries/`
        // under the target dir.
        Path versionsDir = installDir.resolve("versions");
        Path librariesDir = installDir.resolve("libraries");
        if (!Files.isDirectory(versionsDir) || !Files.isDirectory(librariesDir)) {
            throw new GradleException(
                    "Allay AL-047: " + loaderName + " installer completed but did not write "
                            + "versions/ or libraries/ under " + installDir + " — check "
                            + logFile + " for installer-side errors.");
        }

        // Write the marker last, with the (loader, version, mc) triple
        // baked in so a tampered marker is obviously stale.
        Files.writeString(marker,
                "loader=" + loaderName + "\n"
                        + "loaderVersion=" + loaderVer + "\n"
                        + "minecraftVersion=" + mcVer + "\n");

        getLogger().lifecycle(
                "Allay AL-047: {} {} install complete ({})", loaderName, loaderVer, installDir);
    }

    private static String resolveMainClass(Path jar) throws IOException {
        try (JarFile jf = new JarFile(jar.toFile())) {
            Manifest manifest = jf.getManifest();
            if (manifest == null) {
                throw new GradleException(
                        "Allay AL-047: installer jar " + jar + " has no MANIFEST.MF; "
                                + "cannot resolve Main-Class for headless invocation.");
            }
            String mc = manifest.getMainAttributes().getValue("Main-Class");
            if (mc == null || mc.isBlank()) {
                throw new GradleException(
                        "Allay AL-047: installer jar " + jar + " manifest has no Main-Class; "
                                + "cannot resolve entry point for headless invocation.");
            }
            return mc;
        }
    }
}
