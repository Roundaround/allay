package me.roundaround.allay.gamepatch;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/**
 * Inject a single sentinel resource entry into a copy of the raw Mojang
 * client JAR so NeoForge's {@code GameLocator} recognises it as a
 * merged Minecraft+NeoForge jar at dev launch.
 *
 * <p>Background. NeoForge's {@code GameLocator.preventLoadingOfObfuscatedClientJar}
 * scans the classpath for anything carrying {@code net/minecraft/DetectedVersion.class}
 * and claims it (so the loader doesn't try to mount it as a module) <em>unless</em>
 * the same jar also contains {@code META-INF/neoforge.mods.toml}. The presence of
 * that file is the loader's "I'm a patched/merged jar, treat me as the Minecraft
 * mod" signal. Without it, the raw Mojang jar gets claimed and NeoForge then
 * can't find {@code net/minecraft/DetectedVersion.class} anywhere else on the
 * classpath; {@code RequiredSystemFiles.find} reports the missing files and
 * {@code handleMergedMinecraftAndNeoForgeJar} returns a null mod, leaving
 * {@code FMLLoader.runDiscovery}'s {@code minecraftVersion} null. That nulls
 * propagate into {@code new VersionSupportMatrix(versionInfo)}'s
 * {@code new DefaultArtifactVersion(versionInfo.mcVersion())} call, which throws
 * NPE — the exact failure shape examplemod:neoforge:runClient surfaces.
 *
 * <p>ModDevGradle / NeoGradle solve this the same way: their dev launch builds
 * a "joined" jar that carries the loader manifest entry alongside Minecraft's
 * own classes. We do the cheap version here — copy the raw Mojang jar and (a)
 * inject the sentinel TOML entry, (b) overlay any additional main-manifest
 * attributes the configurator passes in ({@code Minecraft-Dists: client} for
 * NeoForge dev so {@link NeoForgeDevDistCleaner#getMaskedFiles} doesn't fail
 * the missing-attribute check).
 *
 * <p>Output path:
 * {@code {projectDir}/.gradle/allay/game/versions/{minecraftVersion}/runtime-client.jar}
 * — sibling of {@link PatchGameJarForInjectionTask}'s {@code client.jar} (the
 * AL-015 compile-side patched jar), per-project because the launch-side
 * patch is loader-specific and the consumer might re-cache it for a
 * different loader axis under a sibling subproject.
 *
 * <p>Loader gating happens at the configurator level — the task only
 * registers when {@code activeLoader == NEOFORGE}.
 */
public abstract class PatchClientJarForLaunchTask extends DefaultTask {

    public PatchClientJarForLaunchTask() {
        setGroup("Allay");
        setDescription(
                "Copy the raw Mojang client JAR and inject the sentinel META-INF/neoforge.mods.toml "
                        + "so NeoForge's GameLocator doesn't claim it as an obfuscated launcher jar "
                        + "at dev launch. Output replaces the raw JAR on runtimeOnly for NeoForge "
                        + "consumers; other loaders keep using the raw JAR.");
    }

    /**
     * The raw Mojang client JAR — output of {@code fetchGameJars}. Marked
     * {@link PathSensitivity#NONE} for parity with
     * {@link PatchGameJarForInjectionTask#getRawClientJar()}: the per-Gradle-
     * user-home cache path is stable across machines so absolute-path
     * fingerprinting would needlessly invalidate CI builds.
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getRawClientJar();

    /**
     * Path inside the JAR where the sentinel entry is written
     * ({@code META-INF/neoforge.mods.toml} for NeoForge). Optional —
     * leave unset for consumers that only need the strip-signatures /
     * manifest-overlay / rename-output behavior without a sentinel
     * inject (Forge's {@code client-extra} rename, where the
     * {@code findJarOnClasspath("client-extra")} match is on the
     * output filename rather than a META-INF marker). When unset, the
     * task copies entries through unchanged and skips the trailing
     * inject step. Treated as input for cache invalidation.
     */
    @Input
    @org.gradle.api.tasks.Optional
    public abstract Property<String> getSentinelEntryPath();

    /**
     * Literal content of the sentinel entry. Optional — paired with
     * {@link #getSentinelEntryPath()}. Treated as input for cache
     * invalidation, same rationale.
     */
    @Input
    @org.gradle.api.tasks.Optional
    public abstract Property<String> getSentinelEntryContent();

    /**
     * Additional main-manifest attributes to overlay onto the existing
     * {@code META-INF/MANIFEST.MF}. For NeoForge dev the configurator
     * passes {@code Minecraft-Dists -> "client"} so
     * {@code NeoForgeDevDistCleaner.supportsDistCleaning} sees the
     * attribute and {@code getMaskedFiles} returns empty (no per-file
     * masking entries means the raw Mojang client jar passes through
     * unfiltered). Without this, FMLLoader fails with
     * "{@code NeoForge dev environment Minecraft jar does not have a
     * Minecraft-Dists attribute in its manifest}".
     *
     * <p>Empty map (default) means "leave the manifest as-is". Existing
     * attributes are overwritten on collision so the override is
     * authoritative.
     */
    @Input
    public abstract MapProperty<String, String> getMainManifestOverlay();

    @OutputFile
    public abstract RegularFileProperty getPatchedJar();

    @TaskAction
    public void patch() throws IOException {
        Path rawJar = getRawClientJar().get().getAsFile().toPath();
        Path outJar = getPatchedJar().get().getAsFile().toPath();
        Files.createDirectories(outJar.getParent());

        String entryPath = getSentinelEntryPath().getOrElse("");
        byte[] entryContent = getSentinelEntryContent().getOrElse("").getBytes(StandardCharsets.UTF_8);
        boolean injectSentinel = !entryPath.isEmpty();
        Map<String, String> manifestOverlay = getMainManifestOverlay().get();

        int totalEntries = 0;
        boolean entryAlreadyPresent = false;

        try (JarInputStream in = new JarInputStream(Files.newInputStream(rawJar))) {
            Manifest manifest;
            if (in.getManifest() == null) {
                manifest = new Manifest();
                manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            } else {
                // Build a fresh manifest carrying ONLY the main attributes —
                // the source jar's per-entry sections (signed SHA digests, one
                // per .class entry in Mojang's case) become invalid the
                // moment we strip the .SF / .RSA signature blocks below.
                // Some classloader paths sniff for per-entry "Sealed" /
                // "Specification-Version" attributes, but Mojang's launcher
                // jar only uses entries for digest verification, so dropping
                // them is safe and avoids the JVM warning / occasional
                // silent-exit when the digests can't be matched against the
                // (deleted) signature block.
                manifest = new Manifest();
                manifest.getMainAttributes().putAll(in.getManifest().getMainAttributes());
            }
            for (Map.Entry<String, String> e : manifestOverlay.entrySet()) {
                manifest.getMainAttributes().put(new Attributes.Name(e.getKey()), e.getValue());
            }

            try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(outJar), manifest)) {
                JarEntry entry;
                while ((entry = in.getNextJarEntry()) != null) {
                    totalEntries++;
                    String name = entry.getName();
                    // JarOutputStream's manifest-arg constructor already wrote
                    // META-INF/MANIFEST.MF — skip the raw jar's copy to avoid
                    // duplicate-entry exceptions on close.
                    if (name.equals("META-INF/MANIFEST.MF")) {
                        continue;
                    }
                    // Strip JAR signature files: once we mutate the manifest,
                    // the signed digests are invalid and the JVM throws
                    // SecurityException("Invalid signature file digest for
                    // Manifest main attributes") at class load. Per the JAR
                    // file spec, signature files live at META-INF/*.SF and
                    // are paired with META-INF/*.RSA / .DSA / .EC. Mojang
                    // signs the launcher client.jar with MOJANGCS so the
                    // pair we drop is MOJANGCS.SF + MOJANGCS.RSA.
                    if (isSignatureFile(name)) {
                        continue;
                    }
                    if (injectSentinel && name.equals(entryPath)) {
                        entryAlreadyPresent = true;
                    }
                    JarEntry copy = copyEntry(entry);
                    out.putNextEntry(copy);
                    in.transferTo(new java.io.OutputStream() {
                        @Override public void write(int b) throws IOException { out.write(b); }
                        @Override public void write(byte[] b, int off, int len) throws IOException {
                            out.write(b, off, len);
                        }
                    });
                    out.closeEntry();
                }

                if (injectSentinel && !entryAlreadyPresent) {
                    ZipEntry sentinelEntry = new ZipEntry(entryPath);
                    out.putNextEntry(sentinelEntry);
                    out.write(entryContent);
                    out.closeEntry();
                }
            }
        }

        String sentinelStatus = injectSentinel
                ? (entryAlreadyPresent ? "preserved existing sentinel" : "injected sentinel")
                : "no sentinel inject";
        int finalEntryCount = totalEntries + (injectSentinel && !entryAlreadyPresent ? 1 : 0);
        getLogger().lifecycle(
                "Allay: wrote runtime client JAR with {} + {} manifest overlay attribute(s) "
                        + "({} total entries) — {}",
                sentinelStatus,
                manifestOverlay.size(),
                finalEntryCount,
                outJar.getFileName());
    }

    /**
     * Per the JAR file spec, signature files live under {@code META-INF/}
     * and use one of these extensions. {@code .SF} is the signature file
     * itself (per-entry digest list); the others are the signature block
     * carrying the signer's PKCS#7 / DSA / EC blob over the {@code .SF}.
     * Removing all four covers any signing scheme used in practice.
     */
    private static boolean isSignatureFile(String name) {
        if (!name.startsWith("META-INF/")) {
            return false;
        }
        return name.endsWith(".SF")
                || name.endsWith(".RSA")
                || name.endsWith(".DSA")
                || name.endsWith(".EC");
    }

    /**
     * Copy a {@link JarEntry}'s metadata without size/CRC — the writer
     * recomputes them. Same approach
     * {@link PatchGameJarForInjectionTask#copyEntry(JarEntry)} uses.
     */
    private static JarEntry copyEntry(JarEntry src) {
        JarEntry out = new JarEntry(src.getName());
        if (src.getLastModifiedTime() != null) {
            out.setLastModifiedTime(src.getLastModifiedTime());
        }
        if (src.getComment() != null) {
            out.setComment(src.getComment());
        }
        return out;
    }
}
