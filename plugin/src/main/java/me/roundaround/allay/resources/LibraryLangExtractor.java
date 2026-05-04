package me.roundaround.allay.resources;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Extracts {@code assets/{libNamespace}/lang/*.json} entries from each
 * library bundle JAR into a staging directory, returning the staged file
 * paths so {@link LangFileMerger} can consume them as if they were
 * project-local files (SPEC §5.4 step 4).
 *
 * <p>Two layout choices worth flagging:
 * <ul>
 *   <li>The per-JAR subdirectory ({@code stagingDir/{jarBaseName}/...})
 *       lets multiple library JARs each ship the same filename
 *       ({@code en_us.json}) without colliding on disk before
 *       {@link LangFileMerger} groups them by filename and unions
 *       their entries.</li>
 *   <li>A {@link #deleteRecursively(Path)} helper is exposed so callers
 *       can wipe their staging dir before re-extracting (avoids
 *       inheriting stale entries when bundle contents change between
 *       runs) and again after merging (so the staging area never ships
 *       in the populate output).</li>
 * </ul>
 */
public final class LibraryLangExtractor {

    private LibraryLangExtractor() {
    }

    /**
     * Walk every {@code jarFile} and copy any
     * {@code assets/{libNamespace}/lang/*.json} entry into
     * {@code stagingDir/{jarBaseName}/{filename}}. Returns the staged file
     * paths in iteration order.
     *
     * <p>Non-existent or non-file inputs (e.g. javadoc artifacts that don't
     * resolve to a real JAR) are skipped silently — they're not
     * consumer-facing failures.
     */
    public static List<Path> extract(
            Iterable<java.io.File> jarFiles, String libNamespace, Path stagingDir) throws IOException {
        Files.createDirectories(stagingDir);
        List<Path> extracted = new ArrayList<>();
        String jarLangPath = "assets/" + libNamespace + "/lang/";

        for (java.io.File jarFile : jarFiles) {
            if (!jarFile.isFile()) {
                continue;
            }
            try (FileSystem jarFs = FileSystems.newFileSystem(jarFile.toPath(), (ClassLoader) null)) {
                Path langRoot = jarFs.getPath(jarLangPath);
                if (!Files.isDirectory(langRoot)) {
                    continue;
                }
                Path perJarOut = stagingDir.resolve(stripExtension(jarFile.getName()));
                Files.createDirectories(perJarOut);
                try (Stream<Path> walk = Files.walk(langRoot)) {
                    for (Path entry : (Iterable<Path>) walk::iterator) {
                        if (!Files.isRegularFile(entry) || !entry.toString().endsWith(".json")) {
                            continue;
                        }
                        Path target = perJarOut.resolve(entry.getFileName().toString());
                        Files.copy(entry, target, StandardCopyOption.REPLACE_EXISTING);
                        extracted.add(target);
                    }
                }
            }
        }
        return extracted;
    }

    /**
     * Best-effort recursive delete. Ignores per-file failures — leaving a
     * stale file in the staging dir doesn't affect merged output (the merge
     * already consumed the file before this point).
     */
    public static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // best-effort
                        }
                    });
        }
    }

    private static String stripExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot > 0 ? filename.substring(0, dot) : filename;
    }
}
