package me.roundaround.allay.game;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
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
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * AL-046 Phase 3.7 (SPEC §5.20.3): unwrap Mojang's modern bundled
 * server.jar via installertools' {@code bundler_extract} mode.
 *
 * <h2>Why this exists</h2>
 *
 * Mojang's modern server.jar isn't a runnable MC server JAR — it's
 * a "bundler" wrapping (a) a launcher class, (b) the actual server
 * classes JAR, and (c) the server's library JARs. Tools that want
 * the raw MC server bytecode need to unwrap first.
 *
 * <p>Allay's existing {@link MergeMinecraftJarsTask} uses
 * {@code net.neoforged.installertools:installertools:4.0.16:fatjar}'s
 * {@code PROCESS_MINECRAFT_JAR} task, which handles the bundler
 * unwrap implicitly. The Forge pipeline (Phase 3.7) uses different
 * tooling — {@code net.minecraftforge:mergetool:1.2.5:fatjar} for
 * the merge — and mergetool doesn't do the unwrap, so the bundle
 * extract is a separate explicit step. That's exactly what
 * mcp_config (Forge's NeoForm equivalent) declares.
 *
 * <h2>Tool</h2>
 *
 * {@code net.minecraftforge:installertools:1.3.2:fatjar} (Forge's
 * older installertools, not NeoForged's fork) with
 * {@code --task bundler_extract --input X --output Y --jar-only}.
 * The {@code --jar-only} flag tells the tool to write only the
 * extracted server JAR (not the libraries) to the output path.
 */
public abstract class ExtractServerFromBundleTask extends DefaultTask {

    public ExtractServerFromBundleTask() {
        setGroup("Allay");
        setDescription(
                "Unwrap Mojang's bundled server.jar via Forge installertools' bundler_extract. "
                        + "AL-046 / SPEC §5.20.3 Phase 3.7 (Forge-only).");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getBundledServerJar();

    @Classpath
    public abstract ConfigurableFileCollection getInstallertoolsClasspath();

    @OutputFile
    public abstract RegularFileProperty getUnbundledServerJar();

    @Inject
    public abstract ExecOperations getExecOperations();

    @TaskAction
    public void extract() throws IOException {
        Path bundled = getBundledServerJar().get().getAsFile().toPath();
        Path out = getUnbundledServerJar().get().getAsFile().toPath();
        Files.createDirectories(out.getParent());

        if (Files.exists(out)) {
            Files.delete(out);
        }

        String mainClass = resolveMainClass();

        List<String> args = List.of(
                "--task", "bundler_extract",
                "--input", bundled.toAbsolutePath().toString(),
                "--output", out.toAbsolutePath().toString(),
                "--jar-only");

        getLogger().lifecycle(
                "Allay: unbundling Mojang server.jar via {} ({})",
                bundled.getFileName(), mainClass);

        getExecOperations().javaexec(spec -> {
            spec.classpath(getInstallertoolsClasspath());
            spec.getMainClass().set(mainClass);
            spec.args(args);
        });

        if (!Files.exists(out)) {
            throw new GradleException(
                    "Allay AL-046: installertools bundler_extract completed but did not write "
                            + out + " — check the build log for tool errors.");
        }

        getLogger().lifecycle(
                "Allay: wrote unbundled server.jar ({} bytes)", Files.size(out));
    }

    private String resolveMainClass() throws IOException {
        for (java.io.File f : getInstallertoolsClasspath().getFiles()) {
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
                "Allay AL-046: could not resolve installertools Main-Class from any JAR on the "
                        + "Forge installertools classpath. Expected the :fatjar to declare "
                        + "Main-Class (typically net.minecraftforge.installertools.ConsoleTool).");
    }
}
