package me.roundaround.allay.loaderpatch;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * AL-046 step 2 (SPEC §5.20.1): apply the extracted source patches
 * against AL-011's decompiled MC sources JAR, writing a patched
 * source tree to disk.
 *
 * <h2>Inputs</h2>
 *
 * <ul>
 *   <li>{@link #getRawSourcesJar()} — the {@code client.jar} sources
 *       output by {@code genGameSources} (Vineflower decompile,
 *       shared {@code <gradleUserHome>/caches/allay/game/sources/{ver}/}).
 *       Treated as immutable.</li>
 *   <li>{@link #getPatchesDirectory()} — the
 *       {@code <loaderCache>/patches/} tree from
 *       {@link ExtractLoaderPatchesTask}. Each {@code *.java.patch}
 *       file inside maps to a {@code *.java} source under
 *       {@link #getRawSourcesJar()}.</li>
 * </ul>
 *
 * <h2>Output</h2>
 *
 * A flat source tree at {@link #getOutputDirectory()} containing
 * <em>every</em> .java entry from the raw sources JAR — patched ones
 * have hunks applied; unpatched ones are passed through verbatim.
 * Non-.java entries are dropped (the patched tree is fed into
 * {@code javac}, which doesn't need them). The recompile in
 * {@link CompileLoaderPatchedMcTask} consumes this tree directly.
 *
 * <h2>Error contract (SPEC §5.20.3)</h2>
 *
 * Clean apply or build fail — no "best-effort apply." Every parse
 * failure / hunk failure throws a {@link GradleException} that names:
 * <ol>
 *   <li>the loader id + loader version</li>
 *   <li>the MC version baseline</li>
 *   <li>the relative {@code patches/...} path the failure came from</li>
 *   <li>the parser- or applier-supplied detail (line number, hunk
 *       index, expected old-side content, etc.)</li>
 * </ol>
 * so the build log surfaces the actionable information without
 * spelunking.
 */
public abstract class ApplyLoaderPatchesTask extends DefaultTask {

    public ApplyLoaderPatchesTask() {
        setGroup("Allay");
        setDescription(
                "Apply NeoForge or Forge source patches to AL-011's decompiled MC sources; "
                        + "write the patched .java tree for the loader-patched MC recompile. "
                        + "AL-046 (SPEC §5.20.1).");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getRawSourcesJar();

    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getPatchesDirectory();

    /** Used only for the error message — names the loader in build-log diagnostics. */
    @Input
    public abstract Property<String> getLoaderId();

    /** Used only for the error message — names the loader version. */
    @Input
    public abstract Property<String> getLoaderVersion();

    /** Used only for the error message — names the MC baseline. */
    @Input
    public abstract Property<String> getMinecraftVersion();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void applyAll() throws IOException {
        Path outDir = getOutputDirectory().get().getAsFile().toPath();
        Path patchesDir = getPatchesDirectory().get().getAsFile().toPath();
        Path rawJar = getRawSourcesJar().get().getAsFile().toPath();
        String loaderId = getLoaderId().get();
        String loaderVer = getLoaderVersion().get();
        String mcVer = getMinecraftVersion().get();

        cleanDirectory(outDir);

        int totalEntries = 0;
        int copiedJavaEntries = 0;
        int patchedEntries = 0;
        int patchFilesSeen = 0;

        try (JarFile jar = new JarFile(rawJar.toFile())) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                totalEntries++;
                String name = entry.getName();
                if (entry.isDirectory() || !name.endsWith(".java")) {
                    continue;
                }
                copiedJavaEntries++;

                // Decompile output uses the same a/b path shape patches do
                // (no `src/main/java/` prefix; the .java entry IS the path).
                // The matching patch file lives at <patchesDir>/<rel>.patch.
                String sourceText = new String(jar.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8);
                List<String> sourceLines = splitPreservingTrailingEmpty(sourceText);

                Path patchFile = patchesDir.resolve(name + ".patch");
                if (Files.isRegularFile(patchFile)) {
                    patchFilesSeen++;
                    UnifiedDiffPatch patch = parseWithContext(patchFile, name, loaderId, loaderVer, mcVer);
                    List<String> patched = applyWithContext(
                            sourceLines, patch, patchFile, loaderId, loaderVer, mcVer);
                    sourceLines = patched;
                    patchedEntries++;
                }

                Path dest = outDir.resolve(name);
                Files.createDirectories(dest.getParent());
                Files.writeString(dest, joinLines(sourceLines), StandardCharsets.UTF_8);
            }
        }

        // Sanity check: every patch file under patchesDir SHOULD have
        // been matched to a source entry above. A patch that doesn't
        // find a target indicates either a stale patch tree or that
        // we resolved the wrong sources JAR — either way the build
        // can't produce a coherent patched MC, so fail loud.
        long totalPatchFiles = countPatchFiles(patchesDir);
        if (patchFilesSeen != totalPatchFiles) {
            throw new GradleException(
                    "AL-046 (" + loaderId + "@" + loaderVer + ", MC " + mcVer
                            + "): saw " + patchFilesSeen + " patch matches but the patches directory "
                            + "contains " + totalPatchFiles + " *.java.patch files. Orphan patches:\n"
                            + describeOrphans(patchesDir, rawJar));
        }

        getLogger().lifecycle(
                "Allay: applied {} of {} loader patches against {} .java entries (loader={}@{}, MC={})",
                patchedEntries, totalPatchFiles, copiedJavaEntries, loaderId, loaderVer, mcVer);

        if (totalEntries == 0) {
            throw new IOException("Raw sources JAR " + rawJar.getFileName() + " contained no entries.");
        }
    }

    private static UnifiedDiffPatch parseWithContext(
            Path patchFile, String targetRel, String loaderId, String loaderVer, String mcVer) throws IOException {
        String body = Files.readString(patchFile, StandardCharsets.UTF_8);
        try {
            return UnifiedDiffParser.parse(targetRel, body);
        } catch (UnifiedDiffParser.PatchParseException e) {
            throw new GradleException(
                    "AL-046 (" + loaderId + "@" + loaderVer + ", MC " + mcVer + "): failed to parse "
                            + patchRelFromAbsolute(patchFile) + " — " + e.getMessage(), e);
        }
    }

    private static List<String> applyWithContext(
            List<String> source, UnifiedDiffPatch patch, Path patchFile,
            String loaderId, String loaderVer, String mcVer) {
        try {
            return UnifiedDiffApplier.apply(source, patch);
        } catch (UnifiedDiffApplier.PatchApplyException e) {
            throw new GradleException(
                    "AL-046 (" + loaderId + "@" + loaderVer + ", MC " + mcVer + "): failed to apply "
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

    private static String describeOrphans(Path patchesDir, Path rawJar) throws IOException {
        List<String> rels = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(patchesDir)) {
            walk.filter(p -> p.getFileName().toString().endsWith(".java.patch")).forEach(p -> {
                String rel = patchesDir.relativize(p).toString().replace('\\', '/');
                rels.add(rel);
            });
        }
        // Build a set of source-relative .java entries we DO see in the
        // raw sources JAR, so the orphan list is the cross-difference.
        java.util.Set<String> seen = new java.util.HashSet<>();
        try (JarFile jar = new JarFile(rawJar.toFile())) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (!entry.isDirectory() && entry.getName().endsWith(".java")) {
                    seen.add(entry.getName());
                }
            }
        }
        List<String> orphans = new ArrayList<>();
        for (String rel : rels) {
            String src = rel.substring(0, rel.length() - ".patch".length());
            if (!seen.contains(src)) {
                orphans.add("  " + rel);
            }
        }
        Collections.sort(orphans);
        // Cap the listing — a large drift can otherwise dump thousands
        // of lines into the build log. The full diff is recoverable from
        // the cache + jar listing if needed.
        if (orphans.size() > 20) {
            int extra = orphans.size() - 20;
            orphans = new ArrayList<>(orphans.subList(0, 20));
            orphans.add("  ... and " + extra + " more");
        }
        return String.join("\n", orphans);
    }

    /**
     * Java's {@code String.split} drops trailing empties by default; the
     * regex-arg overload with limit=-1 preserves them, but the original
     * file might or might not end with {@code \n}. Standardize on
     * "every newline produces a list element" so applying hunks at the
     * very end of the file behaves consistently.
     */
    private static List<String> splitPreservingTrailingEmpty(String text) {
        // Normalize CRLF → LF first so the hunk side and source side
        // agree on line termination (Vineflower writes LF; some diff
        // tooling writes CRLF). Patches in NeoForge/Forge userdev are
        // LF, so we don't have to symmetrize CR-only.
        text = text.replace("\r\n", "\n");
        return new ArrayList<>(Arrays.asList(text.split("\n", -1)));
    }

    private static String joinLines(List<String> lines) {
        return String.join("\n", lines);
    }
}
