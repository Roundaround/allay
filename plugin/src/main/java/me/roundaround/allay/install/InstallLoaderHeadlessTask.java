package me.roundaround.allay.install;

import me.roundaround.allay.game.SharedCacheGuard;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;

import javax.inject.Inject;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipFile;

/**
 * Invoke a loader's official production installer headlessly to populate
 * a Mojang-launcher-shaped install tree under Allay's per-user cache.
 * The resulting directory is what compile-classpath wiring and the
 * {@code runClient} JavaExec consume.
 *
 * <h2>What each installer does</h2>
 *
 * Every supported loader publishes an installer jar (NeoForge:
 * {@code net.neoforged:neoforge:<ver>:installer@jar}; Forge:
 * {@code net.minecraftforge:forge:<ver>:installer@jar}; Fabric:
 * {@code net.fabricmc:fabric-installer:<installerVer>}). Each writes
 * the loader's launch profile JSON + libraries into the standard
 * Mojang-launcher layout:
 *
 * <pre>
 * &lt;installDir&gt;/
 *   versions/&lt;profileId&gt;/&lt;profileId&gt;.json   # launch profile (mainClass, libraries, args)
 *   versions/&lt;profileId&gt;/&lt;profileId&gt;.jar    # patched MC binary (NeoForge / Forge only; empty for Fabric)
 *   libraries/&lt;group&gt;/&lt;artifact&gt;/&lt;ver&gt;/...  # the loader + its deps
 * </pre>
 *
 * NeoForge / Forge installers ALSO download Mojang's client jar +
 * vanilla libraries (they need them to apply binpatches). Fabric's
 * installer skips Mojang artifacts (Fabric doesn't patch the MC jar,
 * so the consumer pipeline supplies them via {@code fetchGameJars} +
 * {@code resolveGameLibraries}).
 *
 * <h2>Install-arg surface</h2>
 *
 * Each loader's installer has a different CLI: NeoForge / Forge accept
 * {@code --installClient <dir>}; Fabric uses
 * {@code client -dir <dir> -mcversion <v> -loader <v> -noprofile}.
 * {@link #getInstallArgs()} carries the per-loader arg list verbatim
 * — built in {@code LoaderInstallConfigurator} so the task stays
 * loader-agnostic.
 *
 * <h2>Caching</h2>
 *
 * Output dir lives at
 * {@code <gradleUserHome>/caches/allay/loader-install/<loader>/<loaderVer>-mc<mcVer>/}
 * — keyed the same way's
 * {@link me.roundaround.allay.config.LoaderPatchConfigurator#loaderCacheRoot}
 * keys its outputs, so multiple consumer projects — and multiple subprojects
 * of one build — on the same triple share one install. The directory is
 * {@code @Internal}, deliberately NOT a tracked {@code @OutputDirectory}: N
 * same-triple subprojects each register their own install task pointing at the
 * same global path, and two tasks declaring one {@code @OutputDirectory} trips
 * Gradle's overlapping-output / implicit-dependency validation (a downstream
 * {@code parseLaunchProfile} in subproject A reads the tree subproject B's
 * install wrote, with no declared dependency). Instead the action serializes
 * same-dir installs with an in-daemon lock (parallel builds run task actions on
 * daemon threads) and short-circuits on a {@link SharedCacheGuard} freshness
 * marker — the same fingerprint-marker skip the merge / decompile / patch
 * caches use — so a second subproject or a second build tree reuses the tree
 * instead of re-running the installer.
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
     * Per-(loader, version, mc) install dirs are a shared global cache, so N
     * same-triple subprojects' install tasks target one directory. Their actions
     * run on parallel daemon threads; this map hands out one monitor per absolute
     * install path so only one installs at a time (the rest reuse via
     * {@link SharedCacheGuard}). JVM-scoped — covers within-build parallelism,
     * which is where the collision happens.
     */
    private static final ConcurrentHashMap<String, Object> INSTALL_LOCKS = new ConcurrentHashMap<>();

    private static Object lockFor(Path installDir) {
        return INSTALL_LOCKS.computeIfAbsent(installDir.toAbsolutePath().toString(), key -> new Object());
    }

    public InstallLoaderHeadlessTask() {
        setDescription(
                "Invoke a loader's official installer headlessly to populate a "
                        + "Mojang-launcher-shaped install tree under "
                        + "<gradleUserHome>/caches/allay/loader-install/.");
        getServerInstall().convention(false);
    }

    /**
     * The resolved {@code *-installer.jar} for the active loader. Same
     * shape's userdev resolvers use — a detached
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
     * Loader version string for log lines and the freshness fingerprint. Not
     * passed to the installer (the installer reads its own version
     * from its embedded {@code install_profile.json}).
     */
    @Input
    public abstract Property<String> getLoaderVersion();

    /**
     * Minecraft version string for log lines and the freshness fingerprint.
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

    /**
     * Per-loader installer CLI args. NeoForge / Forge:
     * {@code ["--installClient", <installDir>]}. Fabric:
     * {@code ["client", "-dir", <installDir>, "-mcversion", <v>, "-loader", <v>, "-noprofile"]}.
     * Built in {@link me.roundaround.allay.config.LoaderInstallConfigurator}
     * — the task itself does not inspect the values, just hands them to
     * the installer's javaexec.
     */
    @Input
    public abstract ListProperty<String> getInstallArgs();

    /**
     * Whether this is a {@code --installServer} run. The server install
     * lays out {@code libraries/} + the launch argfile but writes no
     * {@code versions/} tree, so the success probe must not require one.
     * Defaults to false (client install).
     */
    @Input
    public abstract Property<Boolean> getServerInstall();

    /**
     * The shared global install tree. {@code @Internal} (not
     * {@code @OutputDirectory}) so the N same-triple subprojects that each point
     * an install task here don't collide as N declared producers of one output —
     * see the class-level Caching note. Freshness + serialization are handled in
     * the action via {@link SharedCacheGuard} + {@link #lockFor(Path)}.
     */
    @Internal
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

        String fingerprint = installFingerprint(installerJar, loaderName, loaderVer, mcVer);

        // The install dir is a global shared cache keyed by (loader, ver, mc):
        // multiple subprojects on one triple each run an install task here. Hold a
        // per-dir monitor so two installers never write the tree at once, and skip
        // the work when a prior run (this build or another) already left a fresh
        // tree behind. See the class-level Caching note.
        synchronized (lockFor(installDir)) {
            if (SharedCacheGuard.isFresh(installDir, fingerprint)) {
                getLogger().lifecycle(
                        "Allay: reusing cached {} {} install ({})", loaderName, loaderVer, installDir);
                return;
            }
            SharedCacheGuard.invalidate(installDir);
            runInstaller(installDir, installerJar, loaderName, loaderVer, mcVer);
            SharedCacheGuard.markFresh(installDir, fingerprint);
        }

        getLogger().lifecycle(
                "Allay: {} {} install complete ({})", loaderName, loaderVer, installDir);
    }

    /**
     * Fingerprint of everything that determines the install tree's content: the
     * installer jar (its file name carries the version) plus the
     * (loader, version, mc, server, args) tuple. A change busts the
     * {@link SharedCacheGuard} marker so the installer re-runs.
     */
    private String installFingerprint(Path installerJar, String loaderName, String loaderVer, String mcVer) {
        return SharedCacheGuard.classpath(List.of(installerJar.toFile()))
                + ";loader=" + loaderName
                + ";loaderVersion=" + loaderVer
                + ";minecraftVersion=" + mcVer
                + ";server=" + getServerInstall().get()
                + ";args=" + String.join(",", getInstallArgs().get());
    }

    /**
     * Invoke the loader installer into {@code installDir} and probe the result.
     * Caller holds {@link #lockFor(Path)} and has invalidated the freshness marker.
     */
    private void runInstaller(Path installDir, Path installerJar, String loaderName, String loaderVer, String mcVer)
            throws IOException {
        Files.createDirectories(installDir);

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

        purgeCorruptVanillaClientJar(installDir, mcVer);

        String mainClass = resolveMainClass(installerJar);

        List<String> jvmArgs = new ArrayList<>();
        jvmArgs.add("-Djava.awt.headless=true");
        jvmArgs.addAll(getAdditionalJvmArgs().getOrElse(List.of()));

        List<String> args = getInstallArgs().get();
        if (args.isEmpty()) {
            throw new GradleException(
                    "Allay: InstallLoaderHeadlessTask requires getInstallArgs() to be set "
                            + "by the caller (LoaderInstallConfigurator). Empty arg list.");
        }

        getLogger().lifecycle(
                "Allay: installing {} {} (MC {}) into {}",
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
        // installer didn't bail silently. A client install populates
        // `versions/` + `libraries/`; a server install (--installServer)
        // writes only `libraries/` (+ the launch argfile + run scripts),
        // no `versions/` tree.
        Path librariesDir = installDir.resolve("libraries");
        if (getServerInstall().get()) {
            if (!Files.isDirectory(librariesDir)) {
                throw new GradleException(
                        "Allay: " + loaderName + " server installer completed but did not write "
                                + "libraries/ under " + installDir + " — check "
                                + logFile + " for installer-side errors.");
            }
        } else {
            Path versionsDir = installDir.resolve("versions");
            if (!Files.isDirectory(versionsDir) || !Files.isDirectory(librariesDir)) {
                throw new GradleException(
                        "Allay: " + loaderName + " installer completed but did not write "
                                + "versions/ or libraries/ under " + installDir + " — check "
                                + logFile + " for installer-side errors.");
            }
        }
    }

    /**
     * Remove a partial {@code versions/<mc>/<mc>.jar} left behind by an
     * interrupted earlier install (cancelled build, timeout, killed daemon).
     * The NeoForge / Forge installer downloads Mojang's client jar there and,
     * on a re-run, reuses it on existence alone — it checksum-validates every
     * library but NOT that vanilla client jar — so a truncated copy gets fed
     * straight to the binpatcher, which dies with
     * {@code EOFException: Unexpected end of ZLIB input stream} reading the
     * short jar. Purging an unreadable one makes the installer re-download a
     * complete jar; without this the failure is permanent and deterministic
     * (every re-run trusts the same poisoned file). Client installs only —
     * the server track writes no {@code versions/} tree, and Fabric doesn't
     * download a vanilla client jar at all (so the path simply won't exist).
     */
    private void purgeCorruptVanillaClientJar(Path installDir, String mcVer) throws IOException {
        if (getServerInstall().get()) {
            return;
        }
        Path clientJar = installDir.resolve("versions").resolve(mcVer).resolve(mcVer + ".jar");
        if (Files.exists(clientJar) && !isReadableZip(clientJar)) {
            getLogger().lifecycle(
                    "Allay: removing corrupt cached client jar {} (partial download from an "
                            + "earlier interrupted install) so the installer re-fetches it", clientJar);
            Files.delete(clientJar);
        }
    }

    /** Opening a ZipFile reads the central directory; a truncated jar throws. */
    private static boolean isReadableZip(Path jar) {
        try (ZipFile ignored = new ZipFile(jar.toFile())) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static String resolveMainClass(Path jar) throws IOException {
        try (JarFile jf = new JarFile(jar.toFile())) {
            Manifest manifest = jf.getManifest();
            if (manifest == null) {
                throw new GradleException(
                        "Allay: installer jar " + jar + " has no MANIFEST.MF; "
                                + "cannot resolve Main-Class for headless invocation.");
            }
            String mc = manifest.getMainAttributes().getValue("Main-Class");
            if (mc == null || mc.isBlank()) {
                throw new GradleException(
                        "Allay: installer jar " + jar + " manifest has no Main-Class; "
                                + "cannot resolve entry point for headless invocation.");
            }
            return mc;
        }
    }
}
