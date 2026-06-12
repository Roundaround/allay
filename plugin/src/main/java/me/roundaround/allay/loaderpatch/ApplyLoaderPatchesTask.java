package me.roundaround.allay.loaderpatch;

import me.roundaround.allay.game.SharedCacheGuard;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Applies a unified-diff patch set against a
 * decompiled MC source tree, writing a patched .java tree to disk.
 *
 * <h2>Two registration sites</h2>
 *
 * The same task class powers two stages of the loader-patch pipeline (one
 * registration each on every NeoForge / Forge loader subproject):
 *
 * <ol>
 *   <li>{@code :applyNeoFormPatches} — applies NeoForm's
 *       normalization patch set against the raw {@code genGameSources}
 *       output (a JAR). Result is a directory tree of .java files
 *       Allay's Vineflower output should have produced if NeoForm's
 *       baseline-normalization step had run inline.</li>
 *   <li>{@code :applyLoaderPatches} — applies the loader's own
 *       userdev patch set against the NeoForm-normalized tree (a
 *       directory). Result is the patched-MC source tree the IDE
 *       attaches as source.</li>
 * </ol>
 *
 * <h2>Inputs</h2>
 *
 * Exactly one of:
 * <ul>
 *   <li>{@link #getSourceJar()} — a JAR whose {@code .java} entries
 *       form the source tree (the {@code genGameSources} output).</li>
 *   <li>{@link #getSourceDirectory()} — a directory whose
 *       {@code .java} files form the source tree (the output of a
 *       prior patch-apply pass).</li>
 * </ul>
 *
 * Plus:
 * <ul>
 *   <li>{@link #getPatchesDirectory()} — extracted patch tree from
 *       {@link ExtractLoaderPatchesTask}. Each
 *       {@code *.java.patch} file inside maps to a {@code *.java}
 *       source under the source input.</li>
 * </ul>
 *
 * <h2>Output</h2>
 *
 * A flat source tree at {@link #getOutputDirectory()} containing
 * <em>every</em> .java file from the source input — patched ones have
 * hunks applied; unpatched ones are passed through verbatim. Non-.java
 * entries are dropped (the patched tree is fed into {@code javac},
 * which doesn't need them).
 *
 * <h2>Error contract</h2>
 *
 * Clean apply or build fail — no "best-effort apply." Parse + hunk
 * failures throw {@link GradleException} with
 * {@link #getDiagnosticContext()} prepended to the message so the
 * build log names the loader / patch-set / MC version actionably.
 */
public abstract class ApplyLoaderPatchesTask extends DefaultTask {

    public ApplyLoaderPatchesTask() {
        setDescription(
                "Apply a unified-diff patch set to a decompiled MC source tree "
                        + "(JAR or directory input); write the patched .java tree.");
    }

    /**
     * Source JAR — the {@code genGameSources} output for the NeoForm
     * normalization pass, or unset when {@link #getSourceDirectory()}
     * carries the input instead.
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    @Optional
    public abstract RegularFileProperty getSourceJar();

    /**
     * Source directory — the output of a prior patch-apply pass for
     * the chained loader patches step, or unset when
     * {@link #getSourceJar()} carries the input instead.
     */
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    @Optional
    public abstract DirectoryProperty getSourceDirectory();

    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getPatchesDirectory();

    /**
     * Free-form context string surfaced in error messages — e.g.
     * {@code "NeoForge 26.1.2.41-beta, MC 26.1.2"} or
     * {@code "NeoForm 26.1.2-1, MC 26.1.2"}. Lets a hunk-apply
     * failure name both which patch set and which MC baseline the
     * failure is against without spelunking the task graph.
     */
    @Input
    public abstract Property<String> getDiagnosticContext();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    /**
     * Diagnostic-only knob. When {@code true}, hunk apply failures
     * are logged as warnings and the failing patch is SKIPPED (the
     * unpatched source falls through to the output). Useful for
     * surveying how many patches in a set apply against the current
     * pipeline without aborting on the first failure. Default
     * {@code false} — clean apply or build fail
     * is the production contract. Set via project property
     * {@code -Pallay.loaderpatch.continueOnError=true}.
     */
    @Input
    @Optional
    public abstract Property<Boolean> getContinueOnError();

    @TaskAction
    public void applyAll() throws IOException {
        Path outDir = getOutputDirectory().get().getAsFile().toPath();
        Path patchesDir = getPatchesDirectory().get().getAsFile().toPath();
        String ctx = getDiagnosticContext().get();
        boolean continueOnError = getContinueOnError().getOrElse(false);

        boolean haveJar = getSourceJar().isPresent();
        boolean haveDir = getSourceDirectory().isPresent();
        if (haveJar == haveDir) {
            throw new GradleException(
                    "(" + ctx + "): exactly one of sourceJar / sourceDirectory must be set "
                            + "(have sourceJar=" + haveJar + ", sourceDirectory=" + haveDir + ").");
        }

        Path source = haveJar
                ? getSourceJar().get().getAsFile().toPath()
                : getSourceDirectory().get().getAsFile().toPath();
        String fingerprint = "patch|ctx=" + ctx
                + "|src=" + SharedCacheGuard.inputId(source)
                + "|patches=" + SharedCacheGuard.dirDigest(patchesDir)
                + "|continueOnError=" + continueOnError;
        if (SharedCacheGuard.isFresh(outDir, fingerprint)) {
            getLogger().lifecycle(
                    "Allay: reusing cached patched sources from the shared cache → {} ({})",
                    outDir.getFileName(), ctx);
            return;
        }
        SharedCacheGuard.invalidate(outDir);

        cleanDirectory(outDir);

        Map<String, byte[]> sources = haveJar
                ? readSourcesFromJar(getSourceJar().get().getAsFile().toPath())
                : readSourcesFromDirectory(getSourceDirectory().get().getAsFile().toPath());

        int patchedEntries = 0;
        int patchFilesSeen = 0;
        int skippedEntries = 0;

        for (Map.Entry<String, byte[]> entry : sources.entrySet()) {
            String name = entry.getKey();
            byte[] raw = entry.getValue();
            String sourceText = new String(raw, StandardCharsets.UTF_8);
            List<String> sourceLines = splitPreservingTrailingEmpty(sourceText);

            Path patchFile = patchesDir.resolve(name + ".patch");
            if (Files.isRegularFile(patchFile)) {
                patchFilesSeen++;
                UnifiedDiffPatch patch = parseWithContext(patchFile, name, ctx);
                try {
                    sourceLines = applyWithContext(sourceLines, patch, patchFile, ctx);
                    patchedEntries++;
                } catch (RuntimeException e) {
                    if (!continueOnError) {
                        throw e;
                    }
                    getLogger().warn(
                            "Allay ({}): SKIPPING patch (continueOnError=true): {}",
                            ctx, e.getMessage().split("\n", 2)[0]);
                    skippedEntries++;
                }
            }

            Path dest = outDir.resolve(name);
            Files.createDirectories(dest.getParent());
            Files.writeString(dest, joinLines(sourceLines), StandardCharsets.UTF_8);
        }

        // Sanity check: every patch file under patchesDir SHOULD have
        // been matched to a source entry above. A patch that doesn't
        // find a target indicates either a stale patch tree or that
        // we resolved the wrong sources — either way the build can't
        // produce a coherent patched MC, so fail loud.
        long totalPatchFiles = countPatchFiles(patchesDir);
        if (patchFilesSeen != totalPatchFiles) {
            throw new GradleException(
                    "(" + ctx + "): saw " + patchFilesSeen + " patch matches but the patches "
                            + "directory contains " + totalPatchFiles + " *.java.patch files. Orphan "
                            + "patches:\n" + describeOrphans(patchesDir, sources.keySet()));
        }
        SharedCacheGuard.markFresh(outDir, fingerprint);

        getLogger().lifecycle(
                "Allay: applied {} of {} patches against {} .java sources ({} skipped due to continue-on-error) ({})",
                patchedEntries, totalPatchFiles, sources.size(), skippedEntries, ctx);
    }

    /**
     * Read every {@code .java} entry from {@code jarPath} into a
     * relative-path-keyed map. Preserves iteration order (LinkedHashMap)
     * so the write order matches the input JAR's entry order — useful
     * for caching + debug-diffing.
     */
    private static Map<String, byte[]> readSourcesFromJar(Path jarPath) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().endsWith(".java")) {
                    continue;
                }
                try (InputStream in = jar.getInputStream(entry)) {
                    out.put(entry.getName(), in.readAllBytes());
                }
            }
        }
        return out;
    }

    /** Recursively read every {@code .java} file under {@code srcDir}. */
    private static Map<String, byte[]> readSourcesFromDirectory(Path srcDir) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (Stream<Path> walk = Files.walk(srcDir)) {
            walk.sorted()
                    .filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java"))
                    .forEach(p -> {
                        String rel = srcDir.relativize(p).toString().replace('\\', '/');
                        try {
                            out.put(rel, Files.readAllBytes(p));
                        } catch (IOException e) {
                            throw new RuntimeException("Failed to read " + p, e);
                        }
                    });
        }
        return out;
    }

    private static UnifiedDiffPatch parseWithContext(Path patchFile, String targetRel, String ctx)
            throws IOException {
        String body = Files.readString(patchFile, StandardCharsets.UTF_8);
        try {
            return UnifiedDiffParser.parse(targetRel, body);
        } catch (UnifiedDiffParser.PatchParseException e) {
            throw new GradleException(
                    "(" + ctx + "): failed to parse "
                            + patchRelFromAbsolute(patchFile) + " — " + e.getMessage(), e);
        }
    }

    private static List<String> applyWithContext(
            List<String> source, UnifiedDiffPatch patch, Path patchFile, String ctx) {
        try {
            return UnifiedDiffApplier.apply(source, patch);
        } catch (UnifiedDiffApplier.PatchApplyException e) {
            throw new GradleException(
                    "(" + ctx + "): failed to apply "
                            + patchRelFromAbsolute(patchFile) + " — " + e.getMessage(), e);
        }
    }

    private static String patchRelFromAbsolute(Path patchFile) {
        // Build-log readability: surface the loader-cache-relative path
        // (".../loader/{loader}/{ver}/patches/<rel>") so the reader can
        // open the file directly without spelunking the absolute path.
        Path abs = patchFile.toAbsolutePath();
        String s = abs.toString();
        int marker = s.indexOf("/patches/");
        if (marker >= 0) {
            return "patches/" + s.substring(marker + "/patches/".length());
        }
        return s;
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

    private static long countPatchFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return 0L;
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(p -> p.getFileName().toString().endsWith(".java.patch")).count();
        }
    }

    private static String describeOrphans(Path patchesDir, java.util.Set<String> seenSources) throws IOException {
        List<String> rels = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(patchesDir)) {
            walk.filter(p -> p.getFileName().toString().endsWith(".java.patch")).forEach(p -> {
                String rel = patchesDir.relativize(p).toString().replace('\\', '/');
                rels.add(rel);
            });
        }
        List<String> orphans = new ArrayList<>();
        for (String rel : rels) {
            String src = rel.substring(0, rel.length() - ".patch".length());
            if (!seenSources.contains(src)) {
                orphans.add("  " + rel);
            }
        }
        Collections.sort(orphans);
        // Cap the listing — a large drift can otherwise dump thousands
        // of lines into the build log.
        if (orphans.size() > 20) {
            int extra = orphans.size() - 20;
            orphans = new ArrayList<>(orphans.subList(0, 20));
            orphans.add("  ... and " + extra + " more");
        }
        return String.join("\n", orphans);
    }

    /**
     * Java's {@code String.split} drops trailing empties by default; the
     * regex-arg overload with limit=-1 preserves them. CRLF → LF
     * normalization first so the hunk side and source side agree on
     * line termination (Vineflower writes LF; some diff tooling writes
     * CRLF). Patches in NeoForge / Forge userdev are LF, so symmetric
     * CR-only handling isn't needed.
     */
    private static List<String> splitPreservingTrailingEmpty(String text) {
        text = text.replace("\r\n", "\n");
        return new ArrayList<>(Arrays.asList(text.split("\n", -1)));
    }

    private static String joinLines(List<String> lines) {
        return String.join("\n", lines);
    }
}
