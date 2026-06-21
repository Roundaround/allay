package me.roundaround.allay.sources;

import me.roundaround.allay.game.SharedCacheGuard;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Decompiles a merged Minecraft (client + server) JAR into a sources
 * JAR via Vineflower, written to Allay's per-Gradle-user-home game cache
 * so the output is shared across every Allay-using project on this
 * machine. The input jar is wired per decompile profile (see
 * {@link me.roundaround.allay.config.SourcesConfigurator}); this task is
 * input-agnostic.
 *
 * <p>The output JAR's path is
 * {@code {gameCache}/sources/{minecraftVersion}/{profileId}/client.jar} —
 * same shape Vineflower's {@code ConsoleDecompiler} produces (the dest is
 * a directory; the JAR's name is inherited from the input).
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
        setDescription(
                "Decompile the Mojang client JAR via Vineflower into Allay's shared game sources cache "
                        + "({gameCache}/sources/{version}/client.jar).");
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

        List<String> args = new ArrayList<>();
        // Flag set mirrors NeoForm 26.1.2-1's `decompile` function
        // verbatim (config.json on https://maven.neoforged.net/releases/
        // net/neoforged/neoform/26.1.2-1/neoform-26.1.2-1.zip). Matching
        // bit-for-bit is what makes the loader-patch pipeline
        // work — NeoForge / Forge generate their `patches/**` against
        // the output of THIS exact flag combination, so any added /
        // dropped / re-ordered flag risks per-file line drift that
        // pushes hunks out of the applier's fuzz window. Order kept
        // identical to NeoForm's `args` array for direct comparison.
        args.add("--decompile-inner");        // default true, made explicit
        args.add("--remove-bridge");          // default true, made explicit
        args.add("--decompile-generics");     // default true, made explicit
        // --ascii-strings encodes non-ASCII chars as a unicode escape; required
        // for patch baselines that ship with the same convention (the
        // `販` literal in DirectStateAccess hunk 3 is one example).
        args.add("--ascii-strings");
        args.add("--remove-synthetic");       // default true, made explicit
        // --include-classpath gives Vineflower type info from the JRE
        // and library classpath. Same role -jrt=1 used to serve, with
        // wider scope. NeoForm sets it; without it generic-bound
        // reconstruction may emit raw names that drift from the patch
        // baseline.
        args.add("--include-classpath");
        // --ignore-invalid-bytecode lets Vineflower carry on through
        // malformed bytecode rather than failing the whole decompile.
        // NeoForm sets this; some Mojang classes in 26.1 trip the
        // default validator.
        args.add("--ignore-invalid-bytecode");
        // --bytecode-source-mapping + --dump-code-lines add line-table
        // info as zip-entry extra data (NOT as inline source). Doesn't
        // affect text output line count; included to match NeoForm
        // verbatim so any future Vineflower behavior that's gated on
        // these flags also matches.
        args.add("--bytecode-source-mapping");
        args.add("--dump-code-lines");
        // --indent-string="    " (4 spaces). Vineflower's default is 3.
        args.add("--indent-string=    ");
        // --log-level=WARN: suppress per-class INFO chatter; matches
        // NeoForm and keeps the build log readable.
        args.add("--log-level=WARN");

        // `args` holds only the stable flag set here (the cfg / input / output
        // paths are appended below), so it fingerprints a Vineflower-version or
        // flag-set change — either of which must re-decompile even when an
        // older client.jar already sits in the shared cache.
        String fingerprint = "decompile|tool="
                + SharedCacheGuard.classpath(getVineflowerClasspath().getFiles())
                + "|in=" + SharedCacheGuard.inputId(clientJar)
                + "|flags=" + String.join(",", args);
        if (SharedCacheGuard.isFresh(outJar, fingerprint)) {
            getLogger().lifecycle(
                    "Allay: reusing cached decompiled sources from the shared cache → {}",
                    outJar.getFileName());
            return;
        }
        SharedCacheGuard.invalidate(outJar);
        // A stale leftover from a partial prior run would make Vineflower
        // append to / refuse the existing JAR, so wipe first.
        if (Files.exists(outJar)) {
            Files.delete(outJar);
        }

        // NeoForm passes libraries via `-cfg=<file>` — a text file with
        // one library JAR path per line — rather than repeating `-e=`
        // per JAR. Functionally similar but the `-cfg` path tends to be
        // exercised more in Vineflower's main flow and any future
        // version-specific quirks around library loading manifest there
        // first. Match NeoForm verbatim by writing a sibling cfg file
        // and pointing at it.
        Path libsCfg = outDir.resolve("vineflower-libraries.cfg");
        try (var writer = Files.newBufferedWriter(libsCfg, StandardCharsets.UTF_8)) {
            for (java.io.File libJar : getLibraryJars().getFiles()) {
                if (libJar.isFile() && libJar.getName().endsWith(".jar")) {
                    writer.write(libJar.getAbsolutePath());
                    writer.newLine();
                }
            }
        }
        args.add("-cfg=" + libsCfg.toAbsolutePath());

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
        SharedCacheGuard.markFresh(outJar, fingerprint);

        getLogger().lifecycle(
                "Allay: wrote {} ({} bytes) to the shared game sources cache",
                outJar.getFileName(),
                Files.size(outJar));
    }
}
