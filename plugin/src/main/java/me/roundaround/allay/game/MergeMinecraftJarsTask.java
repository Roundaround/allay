package me.roundaround.allay.game;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;

import javax.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Prerequisite: merge Mojang's client + server JARs
 * into a single joined JAR via {@code net.neoforged.installertools}'s
 * {@code PROCESS_MINECRAFT_JAR} task.
 *
 * <h2>Why this exists</h2>
 *
 * The {@code net.neoforged:vineflower-plugins} pack's {@code add-onlyin}
 * plugin attributes {@code @OnlyIn(Dist.CLIENT)} / {@code @OnlyIn(Dist.SERVER)}
 * annotations to decompiled classes based on a dist-manifest sidecar
 * that {@code PROCESS_MINECRAFT_JAR} writes when it merges client and
 * server. Without the merged input, the plugin no-ops and Vineflower's
 * output carries no {@code @OnlyIn} annotations — every NeoForge / Forge
 * source patch whose context lines include {@code @OnlyIn(...)} then
 * fails to match.
 *
 * <p>NeoForm's pipeline calls this exact tool with these exact arguments
 * as its first step (see {@code config.json} on
 * {@code net.neoforged:neoform:26.1.2-1}). Replicating it bit-for-bit
 * keeps the downstream decompile output as close to NeoForge's patch
 * baseline as Allay's substrate allows.
 *
 * <h2>Output</h2>
 *
 * A single JAR at {@code <gameCache>/versions/{mcVersion}/joined.jar}
 * containing every class from the client JAR plus every class from the
 * server JAR (deduplicated by class name; on collision the client
 * version wins), with manifest annotations the
 * {@code add-onlyin} plugin reads to attribute dists.
 *
 * <h2>{@code --no-mod-manifest}</h2>
 *
 * The flag tells installertools NOT to write its mod-manifest sidecar
 * (a Forge-specific NeoForm artifact). Allay doesn't need it — only the
 * joined classes + dist info. Matches NeoForm 26.1.2-1 verbatim.
 */
public abstract class MergeMinecraftJarsTask extends DefaultTask {

    /**
     * {@code main} class of the installertools fatjar. Stable across
     * the 4.0.x line; bump when installertools moves the entry point.
     */
    private static final String INSTALLERTOOLS_MAIN = "net.neoforged.installertools.ConsoleTool";

    public MergeMinecraftJarsTask() {
        setDescription(
                "Merge Mojang's client + server JARs into a single joined JAR via "
                        + "installertools' PROCESS_MINECRAFT_JAR step. The joined JAR carries "
                        + "the dist-manifest the vineflower-plugins `add-onlyin` plugin reads "
                        + "to attribute @OnlyIn(Dist.CLIENT/SERVER) annotations during decompile. "
                        + "Prerequisite for the NeoForge/Forge source-patch pipeline.");
    }

    /**
     * Raw Mojang client JAR — output of {@code fetchGameJars}. Marked
     * {@link PathSensitivity#NONE} for parity with sibling cache-keyed
     * tasks (the per-Gradle-user-home path is stable; absolute-path
     * fingerprinting would needlessly invalidate CI builds).
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getClientJar();

    /** Raw Mojang server JAR. Same path-sensitivity rationale. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getServerJar();

    /**
     * Installertools fatjar's runtime classpath. Resolved from the
     * {@code installertools} configuration {@link
     * me.roundaround.allay.config.GameArtifactConfigurator} registers,
     * scoped to {@code net.neoforged.installertools:installertools:V:fatjar}.
     */
    @Classpath
    public abstract ConfigurableFileCollection getInstallertoolsClasspath();

    @OutputFile
    public abstract RegularFileProperty getJoinedJar();

    @Inject
    public abstract ExecOperations getExecOperations();

    @TaskAction
    public void merge() throws IOException {
        Path clientJar = getClientJar().get().getAsFile().toPath();
        Path serverJar = getServerJar().get().getAsFile().toPath();
        Path outJar = getJoinedJar().get().getAsFile().toPath();
        Files.createDirectories(outJar.getParent());

        String fingerprint = "merge|tool="
                + SharedCacheGuard.classpath(getInstallertoolsClasspath().getFiles())
                + "|client=" + SharedCacheGuard.inputId(clientJar)
                + "|server=" + SharedCacheGuard.inputId(serverJar);
        if (SharedCacheGuard.isFresh(outJar, fingerprint)) {
            getLogger().lifecycle(
                    "Allay: reusing cached merged client+server JAR from the shared cache → {}",
                    outJar.getFileName());
            return;
        }
        SharedCacheGuard.invalidate(outJar);

        // Stale leftover from a partial prior run would make
        // installertools append-or-refuse; wipe first.
        if (Files.exists(outJar)) {
            Files.delete(outJar);
        }

        // Argument list mirrors NeoForm 26.1.2-1's preProcessJar
        // function verbatim. PROCESS_MINECRAFT_JAR is the task id;
        // --no-mod-manifest suppresses a Forge-specific sidecar Allay
        // doesn't need.
        List<String> args = List.of(
                "--task", "PROCESS_MINECRAFT_JAR",
                "--input", clientJar.toAbsolutePath().toString(),
                "--input", serverJar.toAbsolutePath().toString(),
                "--output", outJar.toAbsolutePath().toString(),
                "--no-mod-manifest");

        getLogger().lifecycle(
                "Allay: merging Mojang client+server JARs via installertools → {}",
                outJar.getFileName());

        getExecOperations().javaexec(spec -> {
            spec.classpath(getInstallertoolsClasspath());
            spec.getMainClass().set(INSTALLERTOOLS_MAIN);
            spec.args(args);
        });

        if (!Files.exists(outJar)) {
            throw new IOException(
                    "installertools PROCESS_MINECRAFT_JAR completed but did not write "
                            + outJar + " — check the build log for tool errors.");
        }
        SharedCacheGuard.markFresh(outJar, fingerprint);

        getLogger().lifecycle(
                "Allay: wrote merged client+server JAR ({} bytes)", Files.size(outJar));
    }
}
