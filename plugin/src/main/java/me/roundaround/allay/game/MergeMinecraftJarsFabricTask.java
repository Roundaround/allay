package me.roundaround.allay.game;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;

import javax.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Merge Mojang's client + server JARs the way <em>Fabric Loom</em>
 * does — via Fabric's stitch {@code JarMerger} — producing a joined JAR
 * whose side-specific members carry {@code @net.fabricmc.api.Environment(
 * EnvType.CLIENT/SERVER)} instead of NeoForge's {@code @OnlyIn(Dist.…)}.
 *
 * <h2>Why a separate merge from {@link MergeMinecraftJarsTask}</h2>
 *
 * The NeoForge {@code installertools PROCESS_MINECRAFT_JAR} merge that
 * {@code MergeMinecraftJarsTask} runs annotates the merged bytecode with
 * {@code @OnlyIn} from {@code net.neoforged.api.distmarker}. That's correct
 * for the NeoForge decompile baseline, but the Fabric pipeline used to
 * compile against that same joined jar — leaking a NeoForge customization
 * into Fabric and making every {@code @OnlyIn(Dist.CLIENT)} an unresolvable
 * enum constant on the Fabric classpath (a wall of javac warnings, since
 * {@code Dist} isn't a Fabric dependency). Per-loader pipelines must diverge
 * as soon as a step is loader-specific — the merge is exactly such a step —
 * so Fabric does its own, matching what Loom ships.
 *
 * <h2>Bundler extraction</h2>
 *
 * Modern Mojang server downloads are a <em>bundler</em> jar (a launcher
 * {@code net.minecraft.bundler.Main} + {@code META-INF/libraries/**} +
 * the real server at {@code META-INF/versions/<v>/server-<v>.jar}). Stitch
 * merges plain class jars, so this task first extracts the nested server jar
 * (path read from {@code META-INF/versions.list}); {@code installertools}
 * does the equivalent extraction internally, which is why the NeoForge merge
 * task can take the bundler directly.
 *
 * <h2>Output</h2>
 *
 * {@code <gameCache>/versions/{mcVersion}/joined-fabric.jar} — the same merged
 * class set as {@code joined.jar}, with {@code @Environment} in place of
 * {@code @OnlyIn}.
 */
public abstract class MergeMinecraftJarsFabricTask extends DefaultTask {

    /** {@code main} class of stitch — a command dispatcher; we use {@code mergeJar}. */
    private static final String STITCH_MAIN = "net.fabricmc.stitch.Main";

    public MergeMinecraftJarsFabricTask() {
        setDescription(
                "Merge Mojang's client + server JARs via Fabric's stitch JarMerger, producing a "
                        + "joined JAR with @Environment(EnvType.*) side annotations (matching Fabric Loom) "
                        + "rather than NeoForge's @OnlyIn.");
    }

    /** Mojmapped client JAR — output of {@code fetchGameJars}. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getClientJar();

    /** Mojmapped server <em>bundler</em> JAR — output of {@code fetchGameJars}. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getServerBundlerJar();

    /**
     * Stitch + a recent ASM ({@literal >=} 9.9, required for MC 26.1's class
     * file version). Resolved from the {@code stitch} configuration {@link
     * me.roundaround.allay.config.GameArtifactConfigurator} registers. (The
     * {@code mergeJar} path doesn't touch guava, so it's deliberately absent.)
     */
    @Classpath
    public abstract ConfigurableFileCollection getStitchClasspath();

    /** Used only to label the extracted-server temp file. */
    @Input
    public abstract Property<String> getMinecraftVersion();

    @OutputFile
    public abstract RegularFileProperty getJoinedJar();

    @Inject
    public abstract ExecOperations getExecOperations();

    @TaskAction
    public void merge() throws IOException {
        Path clientJar = getClientJar().get().getAsFile().toPath();
        Path bundlerJar = getServerBundlerJar().get().getAsFile().toPath();
        Path outJar = getJoinedJar().get().getAsFile().toPath();
        Files.createDirectories(outJar.getParent());

        String fingerprint = "merge-fabric|tool="
                + SharedCacheGuard.classpath(getStitchClasspath().getFiles())
                + "|client=" + SharedCacheGuard.inputId(clientJar)
                + "|bundler=" + SharedCacheGuard.inputId(bundlerJar);
        if (SharedCacheGuard.isFresh(outJar, fingerprint)) {
            getLogger().lifecycle(
                    "Allay: reusing cached Fabric merged client+server JAR from the shared cache → {}",
                    outJar.getFileName());
            return;
        }
        SharedCacheGuard.invalidate(outJar);

        Path extractedServer = outJar.getParent()
                .resolve("server-" + getMinecraftVersion().get() + "-extracted.jar");
        extractBundledServer(bundlerJar, extractedServer);

        // Stale leftover would make stitch refuse-or-append; wipe first.
        if (Files.exists(outJar)) {
            Files.delete(outJar);
        }

        List<String> args = List.of(
                "mergeJar",
                clientJar.toAbsolutePath().toString(),
                extractedServer.toAbsolutePath().toString(),
                outJar.toAbsolutePath().toString());

        getLogger().lifecycle(
                "Allay: merging Mojang client+server JARs via stitch (Fabric / @Environment) → {}",
                outJar.getFileName());

        getExecOperations().javaexec(spec -> {
            spec.classpath(getStitchClasspath());
            spec.getMainClass().set(STITCH_MAIN);
            spec.args(args);
        });

        if (!Files.exists(outJar)) {
            throw new GradleException(
                    "stitch mergeJar completed but did not write " + outJar
                            + " — check the build log for tool errors.");
        }
        SharedCacheGuard.markFresh(outJar, fingerprint);
        getLogger().lifecycle(
                "Allay: wrote Fabric merged client+server JAR ({} bytes)", Files.size(outJar));
    }

    /**
     * Pull the real server jar out of the bundler. The bundler lists its
     * embedded versions in {@code META-INF/versions.list} as tab-separated
     * {@code <sha256>\t<id>\t<relative-path>} rows; the jar entry is
     * {@code META-INF/versions/<relative-path>}. There's exactly one server
     * entry, so the first row wins.
     */
    private static void extractBundledServer(Path bundlerJar, Path out) throws IOException {
        try (ZipFile zip = new ZipFile(bundlerJar.toFile())) {
            ZipEntry list = zip.getEntry("META-INF/versions.list");
            if (list == null) {
                throw new GradleException(
                        "Server jar " + bundlerJar + " has no META-INF/versions.list — not a bundler? "
                                + "Cannot extract the server classes for the Fabric merge.");
            }
            String firstRow;
            try (InputStream in = zip.getInputStream(list)) {
                firstRow = new String(in.readAllBytes()).lines()
                        .filter(l -> !l.isBlank())
                        .findFirst()
                        .orElseThrow(() -> new GradleException(
                                "META-INF/versions.list in " + bundlerJar + " is empty."));
            }
            String[] cols = firstRow.split("\t");
            if (cols.length < 3) {
                throw new GradleException(
                        "Unexpected META-INF/versions.list row in " + bundlerJar + ": '" + firstRow + "'");
            }
            String entryPath = "META-INF/versions/" + cols[2].trim();
            ZipEntry serverEntry = zip.getEntry(entryPath);
            if (serverEntry == null) {
                throw new GradleException(
                        "Bundler " + bundlerJar + " is missing its listed server entry " + entryPath);
            }
            Files.createDirectories(out.getParent());
            try (InputStream in = zip.getInputStream(serverEntry)) {
                Files.copy(in, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
}
