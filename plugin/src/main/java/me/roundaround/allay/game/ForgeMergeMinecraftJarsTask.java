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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * AL-046 Phase 3.7 (SPEC §5.20.3): merge Mojang's client + unbundled
 * server jars via {@code net.minecraftforge:mergetool:1.2.5:fatjar}'s
 * default merge mode, producing the joined jar Forge's binpatches
 * checksum-match against.
 *
 * <h2>Why this instead of the existing installertools merge</h2>
 *
 * Allay's {@link MergeMinecraftJarsTask} uses
 * {@code net.neoforged.installertools:installertools:4.0.16:fatjar}'s
 * {@code PROCESS_MINECRAFT_JAR} task — that's what NFRT/NeoForm
 * (NeoForge's toolchain) does. It stamps {@code @OnlyIn} annotations
 * on every client-only / server-only class, which matches what
 * NeoForge's binpatches expect.
 *
 * <p>Forge's binpatches expect a DIFFERENT baseline: mcp_config's
 * {@code merge} step uses
 * {@code net.minecraftforge:mergetool:1.2.5:fatjar} with
 * {@code --inject false --keep-data}. {@code --inject false}
 * suppresses {@code @OnlyIn} annotation injection (mergetool's
 * default would inject them); {@code --keep-data} preserves
 * non-class resources from both sides. The output bytecode differs
 * from installertools' merge in ways beyond just annotation
 * suppression (manifest handling, class-attribute ordering, possibly
 * other transformations) — Phase 3.6's strip-all-@OnlyIn
 * post-processing wasn't enough to close the gap.
 *
 * <h2>Pre-step: bundle extract</h2>
 *
 * Mojang's modern server.jar is a bundler wrapping the actual server
 * classes JAR. installertools' {@code PROCESS_MINECRAFT_JAR} unwraps
 * implicitly; mergetool doesn't. Allay's
 * {@link ExtractServerFromBundleTask} runs as a prerequisite to
 * produce the raw server classes JAR mergetool needs.
 *
 * <h2>Output</h2>
 *
 * Joined client+server JAR at {@link #getOutputJar()} with no
 * {@code @OnlyIn} annotations and Forge-mergetool's class-attribute
 * conventions. This is the input to Forge's
 * {@code applyBinpatches} step (per Phase 3.6/3.7's revised
 * Forge pipeline).
 */
public abstract class ForgeMergeMinecraftJarsTask extends DefaultTask {

    public ForgeMergeMinecraftJarsTask() {
        setGroup("Allay");
        setDescription(
                "Merge Mojang's client + unbundled-server JARs via Forge's mergetool "
                        + "(--inject false --keep-data). AL-046 / SPEC §5.20.3 Phase 3.7 "
                        + "(Forge-only; Allay's installertools merge handles NeoForge / Fabric).");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getClientJar();

    /**
     * Unbundled server JAR — output of
     * {@link ExtractServerFromBundleTask}, NOT the raw Mojang bundler.
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getUnbundledServerJar();

    /**
     * Annotation-base version string for mergetool's {@code --ann} arg.
     * mcp_config sets this to the MC version (e.g. {@code "26.1"});
     * Allay does the same.
     */
    @Input
    public abstract Property<String> getAnnotationVersion();

    @Classpath
    public abstract ConfigurableFileCollection getMergetoolClasspath();

    @OutputFile
    public abstract RegularFileProperty getOutputJar();

    @Inject
    public abstract ExecOperations getExecOperations();

    @TaskAction
    public void merge() throws IOException {
        Path client = getClientJar().get().getAsFile().toPath();
        Path server = getUnbundledServerJar().get().getAsFile().toPath();
        Path out = getOutputJar().get().getAsFile().toPath();
        Files.createDirectories(out.getParent());

        if (Files.exists(out)) {
            Files.delete(out);
        }

        String mainClass = resolveMainClass();
        String annVersion = getAnnotationVersion().get();

        // Args match mcp_config 26.1-...'s `merge` function exactly.
        // --inject false suppresses @OnlyIn injection; --keep-data
        // preserves non-class resources.
        List<String> args = List.of(
                "--client", client.toAbsolutePath().toString(),
                "--server", server.toAbsolutePath().toString(),
                "--ann", annVersion,
                "--output", out.toAbsolutePath().toString(),
                "--inject", "false",
                "--keep-data");

        getLogger().lifecycle(
                "Allay: merging Mojang client+server via Forge mergetool ({}) — --inject=false "
                        + "for binpatch-baseline match", mainClass);

        getExecOperations().javaexec(spec -> {
            spec.classpath(getMergetoolClasspath());
            spec.getMainClass().set(mainClass);
            spec.args(args);
            // Mergetool processes every Mojang class via ASM; bump
            // heap for full MC.
            spec.jvmArgs("-Xmx2g");
        });

        if (!Files.exists(out)) {
            throw new GradleException(
                    "Allay AL-046: mergetool merge completed but did not write "
                            + out + " — check the build log for tool errors.");
        }

        getLogger().lifecycle(
                "Allay: wrote Forge-style joined client+server JAR ({} bytes)", Files.size(out));
    }

    private String resolveMainClass() throws IOException {
        for (java.io.File f : getMergetoolClasspath().getFiles()) {
            if (!f.getName().endsWith(".jar")) continue;
            try (JarFile jar = new JarFile(f)) {
                Manifest manifest = jar.getManifest();
                if (manifest == null) continue;
                String mc = manifest.getMainAttributes().getValue("Main-Class");
                if (mc != null && !mc.isBlank()) {
                    return mc;
                }
            }
        }
        throw new GradleException(
                "Allay AL-046: could not resolve mergetool Main-Class from any JAR on the "
                        + "mergetool classpath. Expected the :fatjar to declare Main-Class "
                        + "(typically net.minecraftforge.mergetool.ConsoleMerger).");
    }
}
