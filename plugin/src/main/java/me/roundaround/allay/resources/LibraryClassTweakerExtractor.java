package me.roundaround.allay.resources;

import me.roundaround.allay.classtweaker.ClassTweaker;
import me.roundaround.allay.classtweaker.ClassTweakerParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Extracts and parses {@code {libNamespace}.classtweaker} entries from
 * each library bundle JAR (SPEC §5.17.5). Returns parsed
 * {@link ClassTweaker} models so {@link PopulateModResourcesTask} can
 * feed them into {@link ClassTweaker#union(java.util.Collection)}
 * alongside the consumer's own class tweaker.
 *
 * <p>Unlike {@link LibraryLangExtractor}, there's at most one class
 * tweaker per library JAR (the file is namespaced by libNamespace, not
 * by locale), and the consumer always has a single libNamespace at
 * bundle time (one library is bundled per project). The extractor
 * therefore returns in-memory models rather than staging files on disk.
 *
 * <p>Parse errors are rethrown with the offending JAR's filename
 * prefixed to the message so build-log diagnostics point at the right
 * library when a library JAR ships a malformed or non-{@code official}
 * class tweaker.
 */
public final class LibraryClassTweakerExtractor {

    private LibraryClassTweakerExtractor() {
    }

    /**
     * Walk every {@code jarFile} for a {@code {libNamespace}.classtweaker}
     * entry at the JAR's root. Parse each one found and return the
     * resulting {@link ClassTweaker} models in iteration order.
     *
     * <p>Non-existent or non-file inputs (e.g. unresolved javadoc
     * artifacts) are skipped silently. JARs without a class tweaker at
     * the expected path are also skipped — libraries that don't widen
     * anything ship no class-tweaker file.
     */
    public static List<ClassTweaker> extract(
            Iterable<java.io.File> jarFiles, String libNamespace) throws IOException {
        List<ClassTweaker> extracted = new ArrayList<>();
        String classTweakerPath = libNamespace + ".classtweaker";

        for (java.io.File jarFile : jarFiles) {
            if (!jarFile.isFile()) {
                continue;
            }
            try (FileSystem jarFs = FileSystems.newFileSystem(jarFile.toPath(), (ClassLoader) null)) {
                Path entry = jarFs.getPath(classTweakerPath);
                if (!Files.isRegularFile(entry)) {
                    continue;
                }
                try (BufferedReader reader = Files.newBufferedReader(entry)) {
                    extracted.add(ClassTweakerParser.parse(reader));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException(
                            "Failed to parse class tweaker in library JAR "
                                    + jarFile.getName() + ": " + e.getMessage(), e);
                }
            }
        }
        return extracted;
    }
}
