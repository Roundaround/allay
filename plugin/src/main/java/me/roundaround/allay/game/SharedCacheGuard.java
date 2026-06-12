package me.roundaround.allay.game;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Lets a task short-circuit when its expensive output already sits in the
 * shared per-Gradle-user-home cache from a prior <em>other</em> build tree.
 *
 * <p>Gradle's UP-TO-DATE check is per-build-tree (keyed off {@code .gradle/}
 * execution history), so a second consumer mod re-runs download / merge /
 * decompile / patch tasks even though identical outputs already exist in
 * {@code {gradleUserHome}/caches/allay/}. These guards make the re-execution
 * near-instant: each task writes a sibling {@code <output>.complete} marker
 * holding a SHA-1 of its input fingerprint, and skips when the marker matches.
 *
 * <p>Existence alone is <em>not</em> enough — the cache paths are keyed by MC /
 * loader version, not by the installertools / Vineflower / JST / patch-set
 * version that produced them, so an Allay upgrade must bust the cache. The
 * fingerprint captures the tool classpath (jar names carry versions) plus the
 * immediate inputs; directory/jar inputs produced by another guarded task chain
 * through that task's marker, so freshness propagates down the pipeline.
 */
public final class SharedCacheGuard {

    private SharedCacheGuard() {
    }

    /** Sibling marker for {@code output} (works for file and directory outputs). */
    public static Path markerFor(Path output) {
        return output.resolveSibling(output.getFileName() + ".complete");
    }

    /** True when {@code output} exists and its marker holds {@code fingerprint}'s hash. */
    public static boolean isFresh(Path output, String fingerprint) throws IOException {
        Path marker = markerFor(output);
        if (!Files.exists(output) || !Files.exists(marker)) {
            return false;
        }
        return Files.readString(marker).equals(hash(fingerprint));
    }

    /** Drop the marker before real work so a partial/crashed run never looks complete. */
    public static void invalidate(Path output) throws IOException {
        Files.deleteIfExists(markerFor(output));
    }

    /** Record a fully-successful run. Call only after the output is verified present. */
    public static void markFresh(Path output, String fingerprint) throws IOException {
        Files.writeString(markerFor(output), hash(fingerprint));
    }

    /** Fingerprint of a tool classpath: sorted jar file names (names carry versions). */
    public static String classpath(Iterable<? extends File> files) {
        return StreamSupport.stream(files.spliterator(), false)
                .map(File::getName)
                .sorted()
                .collect(Collectors.joining(";"));
    }

    /**
     * Fingerprint of an input. Chains through the input's own marker when it was
     * produced by another guarded task; otherwise falls back to name+size (files)
     * or a count+bytes digest (directories).
     */
    public static String inputId(Path input) throws IOException {
        Path marker = markerFor(input);
        if (Files.exists(marker)) {
            return "@" + Files.readString(marker);
        }
        if (Files.isRegularFile(input)) {
            return input.getFileName() + ":" + Files.size(input);
        }
        if (Files.isDirectory(input)) {
            return dirDigest(input);
        }
        return "absent";
    }

    /** Cheap content proxy for an unguarded input directory: regular-file count + total bytes. */
    public static String dirDigest(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return "absent";
        }
        long[] acc = {0L, 0L};
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(Files::isRegularFile).forEach(p -> {
                acc[0]++;
                try {
                    acc[1] += Files.size(p);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
        return acc[0] + ":" + acc[1];
    }

    private static String hash(String fingerprint) {
        return MojangDownloader.sha1Hex(fingerprint.getBytes(StandardCharsets.UTF_8));
    }
}
