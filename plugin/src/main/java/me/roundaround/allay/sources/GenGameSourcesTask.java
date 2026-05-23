package me.roundaround.allay.sources;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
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

/**
 * AL-011: decompile the Mojang client JAR into a sources JAR via
 * Vineflower, written to Allay's per-Gradle-user-home game cache so the
 * output is shared across every Allay-using project on this machine.
 *
 * <p>The output JAR's path is
 * {@code {gameCache}/sources/{minecraftVersion}/client.jar} — same shape
 * Vineflower's {@code ConsoleDecompiler} produces (the dest is a
 * directory; the JAR's name is inherited from the input).
 *
 * <h2>Why a separate task instead of inline Java API</h2>
 *
 * Vineflower ships its own copies of a few utility classes (commons
 * cli, etc.) and a forked decompiler core. Bringing those onto the
 * plugin's runtime classpath risks subtle conflicts with Gradle's own
 * environment. Running Vineflower's {@code ConsoleDecompiler} as a
 * forked JVM keeps the decompiler's classpath isolated and matches the
 * pattern Loom uses for its own {@code genSources}.
 *
 * <h2>External-libraries flag</h2>
 *
 * Vineflower's {@code -e=<jar>} flag points the decompiler at jars whose
 * type signatures it should consult while reconstructing generics and
 * inheritance. We wire every JAR under
 * {@code {gameCache}/libraries/} (populated by
 * {@code resolveGameLibraries}) so the decompiled client sources have
 * accurate type info for log4j, slf4j, brigadier, joml, lwjgl, etc.
 *
 * <h2>Caching</h2>
 *
 * Gradle's task-output cache covers the {@code @OutputFile} declaration.
 * The output path lives under the per-Gradle-user-home cache (NOT
 * {@code build/}), so the file persists across {@code clean} and is
 * visible to every sibling project. Multi-loader builds hoist this task
 * onto the root project (see
 * {@link me.roundaround.allay.config.SourcesConfigurator}) so the
 * three loader subprojects share one decompile pass.
 */
public abstract class GenGameSourcesTask extends DefaultTask {

    /**
     * Vineflower's {@code ConsoleDecompiler} main class. Stable across
     * 1.10+ — Vineflower forked the package coordinate from
     * {@code org.jetbrains.java.decompiler} but kept the same FQN for
     * the entry point.
     */
    private static final String VINEFLOWER_MAIN = "org.jetbrains.java.decompiler.main.decompiler.ConsoleDecompiler";

    public GenGameSourcesTask() {
        setGroup("Allay");
        setDescription(
                "Decompile the Mojang client JAR via Vineflower into Allay's shared game sources cache "
                        + "({gameCache}/sources/{version}/client.jar). AL-011.");
    }

    /**
     * The Mojang client JAR — output of {@code fetchGameJars}. Hash
     * verified upstream so this task assumes the bytes are trustworthy.
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getClientJar();

    /**
     * Library JARs Mojang's own code references — populated by
     * {@code resolveGameLibraries}. Passed to Vineflower via
     * {@code -e=<jar>} so the decompiler has accurate type info for
     * generics + supertypes that live outside the client JAR.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getLibraryJars();

    /**
     * Vineflower's runtime classpath. Resolved from the
     * {@code vineflower} configuration the SourcesConfigurator
     * registers — keeps Vineflower's deps off the plugin's own
     * classpath.
     */
    @Classpath
    public abstract ConfigurableFileCollection getVineflowerClasspath();

    /**
     * Output sources JAR. Vineflower's {@code ConsoleDecompiler} writes
     * the output JAR into a destination DIRECTORY with the input's
     * filename — the task derives the dest dir from this file's parent
     * at execution time.
     */
    @OutputFile
    public abstract RegularFileProperty getSourcesJar();

    @Inject
    public abstract ExecOperations getExecOperations();

    @TaskAction
    public void decompile() throws IOException {
        Path clientJar = getClientJar().get().getAsFile().toPath();
        Path outJar = getSourcesJar().get().getAsFile().toPath();
        Path outDir = outJar.getParent();

        Files.createDirectories(outDir);

        // Vineflower 1.10+ output-mode rules: a destination ending in
        // `.jar` writes a JAR; a destination that is an existing
        // directory writes a loose .java tree under it. Older docs
        // (and Loom's older genSources) used the dest-dir form because
        // older Vineflower auto-packed to a JAR named after the input.
        // 1.11.x no longer does that, so pass the JAR filename directly.
        // A stale leftover from a partial prior run would make Vineflower
        // append to / refuse the existing JAR, so wipe first.
        if (Files.exists(outJar)) {
            Files.delete(outJar);
        }

        List<String> args = new ArrayList<>();
        // -iib=1 includes the input bytecode alongside the decompiled
        // sources in the output JAR. Useful for IDEs that present
        // "synthetic class" / "bridge method" listings, and matches
        // what Loom's `genSources` produces.
        args.add("-iib=1");
        // -jrt=1 lets Vineflower consult the running JRE's module path
        // for java.* type info. Without it, references to JDK types
        // come out as raw names.
        args.add("-jrt=1");
        // -log=WARN: suppress Vineflower's per-class INFO chatter so the
        // build log only sees the start banner + any actual problems.
        args.add("-log=WARN");
        // --indent-string="    " (4 spaces). Vineflower's default is 3
        // spaces, but NeoForge and Forge generate their source patches
        // (SPEC §5.20) against a 4-space-indented baseline (the Java
        // standard, what their own decompiler config emits). A
        // mismatched indent string makes every loader patch fail at
        // context-line equality; pinning the indent here is the
        // upstream-style fix.
        args.add("--indent-string=    ");

        for (java.io.File libJar : getLibraryJars().getFiles()) {
            if (libJar.isFile() && libJar.getName().endsWith(".jar")) {
                args.add("-e=" + libJar.getAbsolutePath());
            }
        }

        args.add(clientJar.toAbsolutePath().toString());
        args.add(outJar.toAbsolutePath().toString());

        getLogger().lifecycle(
                "Allay: decompiling {} ({} bytes) via Vineflower with {} external libs",
                clientJar.getFileName(),
                Files.size(clientJar),
                getLibraryJars().getFiles().size());

        // Default Gradle forwards stdout/stderr to the build log; with
        // -log=WARN above, Vineflower only emits its startup banner and
        // any actual problems, which is the right verbosity for this
        // (slow, occasional) task.
        getExecOperations().javaexec(spec -> {
            spec.classpath(getVineflowerClasspath());
            spec.getMainClass().set(VINEFLOWER_MAIN);
            spec.args(args);
        });

        if (!Files.exists(outJar)) {
            throw new IOException(
                    "Vineflower completed but did not emit "
                            + outJar + " — check the build log for decompiler errors.");
        }

        getLogger().lifecycle(
                "Allay: wrote {} ({} bytes) to the shared game sources cache",
                outJar.getFileName(),
                Files.size(outJar));
    }
}
