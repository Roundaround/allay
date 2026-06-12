package me.roundaround.allay.loaderpatch;

import me.roundaround.allay.game.SharedCacheGuard;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputDirectory;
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
import java.util.stream.Stream;

/**
 * Apply NeoForge / Forge source-level
 * access-transformer files to a decompiled MC source tree via
 * NeoForge's Java Source Transformer (JST).
 *
 * <h2>Why source-level (not bytecode-level)</h2>
 *
 * The original design sketched ATs as a bytecode pass parallel
 * to {@code patchGameJarForInjection}. Field investigation against
 * the actual NeoForge userdev pipeline showed ATs need to be applied
 * to <em>source</em> BEFORE the loader's userdev patches apply —
 * otherwise patch context lines (which reflect AT-modified
 * visibility, e.g. {@code boolean isDown} from a {@code default} AT
 * directive) don't match Vineflower's output (which preserves the
 * raw Mojang {@code private boolean isDown}). The post-compile
 * bytecode-level pass originally described is
 * unnecessary because source ATs round-trip cleanly through
 * {@code javac} — compiling AT-modified source produces AT-modified
 * bytecode by construction.
 *
 * <h2>JST integration</h2>
 *
 * JST runs as a forked JVM with its own classpath (IntelliJ Community
 * libraries + the JST CLI). Allay resolves the {@code jst-cli-bundle}
 * coordinate into a dedicated configuration, keeping JST's deps off
 * the plugin's own runtime classpath.
 *
 * <ul>
 *   <li>{@code --in-format=FOLDER --out-format=FOLDER} — source tree
 *       in, source tree out.</li>
 *   <li>{@code --enable-accesstransformers} +
 *       {@code --access-transformer=<file>} (repeated per .cfg).</li>
 *   <li>{@code --libraries-list=<file>} — Mojang library jars JST
 *       needs for type resolution (same set Vineflower consumes).</li>
 * </ul>
 *
 * <h2>No-op fast path</h2>
 *
 * When the AT directory is empty (loader genuinely ships no ATs, or
 * the extract step hasn't run yet in cold cache), the task copies
 * the input tree through unchanged rather than invoking JST. JST
 * with no ATs would no-op anyway but the forked-JVM cost isn't
 * worth paying.
 */
public abstract class ApplyLoaderAccessTransformersTask extends DefaultTask {

    /** JST CLI main class. Stable across the 2.0.x line. */
    private static final String JST_MAIN = "net.neoforged.jst.cli.Main";

    public ApplyLoaderAccessTransformersTask() {
        setDescription(
                "Apply a loader's source-level access transformers to a decompiled MC source tree "
                        + "via JST. Runs between applyNeoFormPatches and applyLoaderPatches so the "
                        + "loader's userdev patches see the AT-modified visibility their context "
                        + "lines were generated against.");
    }

    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getSourceDirectory();

    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getAtsDirectory();

    /**
     * Mojang library JARs JST needs for type resolution — same set
     * {@link me.roundaround.allay.sources.GenGameSourcesTask} feeds
     * Vineflower. Passed to JST via {@code --libraries-list=<file>}.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getLibraryJars();

    /**
     * JST runtime classpath. Resolved from the {@code jst}
     * configuration {@link me.roundaround.allay.config.LoaderPatchConfigurator}
     * registers — keeps JST's deps off the plugin's own classpath.
     */
    @Classpath
    public abstract ConfigurableFileCollection getJstClasspath();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    @Inject
    public abstract ExecOperations getExecOperations();

    @TaskAction
    public void transform() throws IOException {
        Path srcDir = getSourceDirectory().get().getAsFile().toPath();
        Path atsDir = getAtsDirectory().get().getAsFile().toPath();
        Path outDir = getOutputDirectory().get().getAsFile().toPath();

        String fingerprint = "jst|tool="
                + SharedCacheGuard.classpath(getJstClasspath().getFiles())
                + "|src=" + SharedCacheGuard.inputId(srcDir)
                + "|ats=" + SharedCacheGuard.dirDigest(atsDir);
        if (SharedCacheGuard.isFresh(outDir, fingerprint)) {
            getLogger().lifecycle(
                    "Allay: reusing cached access-transformed sources from the shared cache → {}",
                    outDir.getFileName());
            return;
        }
        SharedCacheGuard.invalidate(outDir);

        cleanDirectory(outDir);

        List<Path> atFiles = listAts(atsDir);
        if (atFiles.isEmpty()) {
            // No ATs to apply — copy source through unchanged so
            // downstream tasks see a populated output regardless.
            getLogger().lifecycle(
                    "Allay: no access-transformer files under {}; passing source through unchanged",
                    atsDir);
            copyTree(srcDir, outDir);
            SharedCacheGuard.markFresh(outDir, fingerprint);
            return;
        }

        Path libsCfg = outDir.getParent().resolve(getName() + "-libraries.cfg");
        Files.createDirectories(libsCfg.getParent());
        try (var writer = Files.newBufferedWriter(libsCfg, StandardCharsets.UTF_8)) {
            for (java.io.File libJar : getLibraryJars().getFiles()) {
                if (libJar.isFile() && libJar.getName().endsWith(".jar")) {
                    writer.write(libJar.getAbsolutePath());
                    writer.newLine();
                }
            }
        }

        List<String> args = new ArrayList<>();
        args.add("--in-format=FOLDER");
        args.add("--out-format=FOLDER");
        args.add("--libraries-list=" + libsCfg.toAbsolutePath());
        args.add("--enable-accesstransformers");
        for (Path at : atFiles) {
            args.add("--access-transformer=" + at.toAbsolutePath());
        }
        args.add(srcDir.toAbsolutePath().toString());
        args.add(outDir.toAbsolutePath().toString());

        getLogger().lifecycle(
                "Allay: applying {} access-transformer file(s) to {} via JST",
                atFiles.size(), srcDir.getFileName());

        getExecOperations().javaexec(spec -> {
            spec.classpath(getJstClasspath());
            spec.getMainClass().set(JST_MAIN);
            spec.args(args);
            // JST shades IntelliJ Community libs and needs a decent
            // heap for full MC sources; -Xmx2g matches what NeoGradle
            // sets on its JST forks.
            spec.jvmArgs("-Xmx2g");
        });

        SharedCacheGuard.markFresh(outDir, fingerprint);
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

    private static void cleanDirectory(Path dir) throws IOException {
        if (Files.exists(dir)) {
            try (Stream<Path> walk = Files.walk(dir)) {
                walk.sorted((a, b) -> b.getNameCount() - a.getNameCount()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException e) {
                        throw new RuntimeException("Failed to clean " + p, e);
                    }
                });
            }
        }
        Files.createDirectories(dir);
    }

    private static void copyTree(Path src, Path dest) throws IOException {
        try (Stream<Path> walk = Files.walk(src)) {
            walk.forEach(p -> {
                try {
                    Path rel = src.relativize(p);
                    Path target = dest.resolve(rel.toString());
                    if (Files.isDirectory(p)) {
                        Files.createDirectories(target);
                    } else {
                        Files.createDirectories(target.getParent());
                        Files.copy(p, target);
                    }
                } catch (IOException e) {
                    throw new RuntimeException("Failed to copy " + p, e);
                }
            });
        }
    }
}
