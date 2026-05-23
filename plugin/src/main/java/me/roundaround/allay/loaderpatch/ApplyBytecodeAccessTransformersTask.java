package me.roundaround.allay.loaderpatch;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.InputDirectory;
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
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * AL-046 Phase 2c (SPEC §5.20.3): apply loader access-transformers
 * to the binpatched MC bytecode jar via NeoForge's
 * {@code installertools PROCESS_MINECRAFT_JAR --access-transformer
 * <file>} mode.
 *
 * <h2>Same tool, different mode</h2>
 *
 * {@link me.roundaround.allay.game.MergeMinecraftJarsTask} invokes
 * {@code PROCESS_MINECRAFT_JAR} with two {@code --input}s (client +
 * server) to merge. This task invokes the same task with one
 * {@code --input} (the binpatched jar) plus one or more
 * {@code --access-transformer} flags. The tool's underlying
 * {@code ProcessMinecraftJar.loadAccessTransformers} reads each AT
 * cfg via ASM, mutates class access flags, and writes the patched
 * bytecode through.
 *
 * <h2>Position in pipeline</h2>
 *
 * Runs after {@link ApplyBinpatchesTask} and before the runtime
 * jar lands on NeoForge / Forge {@code runtimeOnly}. Output is the
 * final runtime-ready MC jar with NeoForge's class additions (from
 * binpatches) PLUS NeoForge's visibility modifications (from ATs).
 *
 * <h2>Why bytecode-level here</h2>
 *
 * The Phase 1.7 source-level AT pass via JST produces an AT-modified
 * source tree — for IDE attach and maintainer source editing. The
 * runtime jar comes from a different path (binpatches against clean
 * bytecode, no source recompile), so it needs its own AT step. The
 * source-level and bytecode-level passes consume the SAME AT cfg
 * files; only the application target differs.
 *
 * <h2>No-op fast path</h2>
 *
 * When the AT directory is empty (loader genuinely ships no ATs),
 * the task copies the input jar through unchanged. Forking
 * installertools with no AT flags would also no-op but the
 * forked-JVM cost isn't worth paying.
 */
public abstract class ApplyBytecodeAccessTransformersTask extends DefaultTask {

    private static final String INSTALLERTOOLS_MAIN = "net.neoforged.installertools.ConsoleTool";

    public ApplyBytecodeAccessTransformersTask() {
        setGroup("Allay");
        setDescription(
                "Apply loader access-transformers to the binpatched MC jar at bytecode level. "
                        + "AL-046 / SPEC §5.20.3.");
    }

    /** Binpatched MC jar from {@link ApplyBinpatchesTask}. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getInputJar();

    /**
     * AT cfg directory from {@link ExtractLoaderAccessTransformersTask}.
     * Same input the Phase 1.7 source-level AT pass consumes — both
     * stages apply the loader's full AT set, one to source for IDE
     * attach and one to bytecode for runtime.
     */
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getAtsDirectory();

    /**
     * Installertools fatjar classpath. Resolved from the
     * {@code installertools} Configuration {@link
     * me.roundaround.allay.config.GameArtifactConfigurator} registers on root —
     * the same one {@link me.roundaround.allay.game.MergeMinecraftJarsTask}
     * resolves from. Reuses the existing registration so this task
     * doesn't add a redundant configuration.
     */
    @Classpath
    public abstract ConfigurableFileCollection getInstallertoolsClasspath();

    @OutputFile
    public abstract RegularFileProperty getOutputJar();

    @Inject
    public abstract ExecOperations getExecOperations();

    @TaskAction
    public void apply() throws IOException {
        Path inputJar = getInputJar().get().getAsFile().toPath();
        Path atsDir = getAtsDirectory().get().getAsFile().toPath();
        Path outJar = getOutputJar().get().getAsFile().toPath();
        Files.createDirectories(outJar.getParent());

        if (Files.exists(outJar)) {
            Files.delete(outJar);
        }

        List<Path> atFiles = listAts(atsDir);
        if (atFiles.isEmpty()) {
            getLogger().lifecycle(
                    "Allay: no access-transformer files under {}; copying binpatched jar through unchanged",
                    atsDir);
            Files.copy(inputJar, outJar);
            return;
        }

        List<String> args = new ArrayList<>();
        args.add("--task");
        args.add("PROCESS_MINECRAFT_JAR");
        args.add("--input");
        args.add(inputJar.toAbsolutePath().toString());
        args.add("--output");
        args.add(outJar.toAbsolutePath().toString());
        // --no-mod-manifest suppresses installertools' Forge-specific
        // mods sidecar; mirrors what MergeMinecraftJarsTask passes.
        args.add("--no-mod-manifest");
        for (Path at : atFiles) {
            args.add("--access-transformer");
            args.add(at.toAbsolutePath().toString());
        }

        getLogger().lifecycle(
                "Allay: applying {} access-transformer file(s) to {} at bytecode level via installertools",
                atFiles.size(), inputJar.getFileName());

        getExecOperations().javaexec(spec -> {
            spec.classpath(getInstallertoolsClasspath());
            spec.getMainClass().set(INSTALLERTOOLS_MAIN);
            spec.args(args);
        });

        if (!Files.exists(outJar)) {
            throw new GradleException(
                    "Allay AL-046: installertools PROCESS_MINECRAFT_JAR completed but did not write "
                            + outJar + " — check the build log for tool errors.");
        }

        getLogger().lifecycle(
                "Allay: wrote bytecode-AT-applied MC jar ({} bytes)", Files.size(outJar));
    }

    private static List<Path> listAts(Path atsDir) throws IOException {
        if (!Files.isDirectory(atsDir)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(atsDir)) {
            return walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".cfg"))
                    .sorted()
                    .toList();
        }
    }
}
