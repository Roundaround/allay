package me.roundaround.allay.resources;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Mirrors per-library {@code assets/{libNamespace}/**} content into the
 * consumer's namespace at populate-output time so dev-mode runs see the
 * same asset layout as the shadow JAR ships in production.
 *
 * <p>{@link LibraryBundleConfigurator#rewriteLibraryResources} moves
 * {@code assets/{libNamespace}/*} → {@code assets/{modId}/*} inside the
 * assembled shadow JAR. At runtime in dev mode, however, the JavaExec
 * classpath sees the consumer's compiled output + each library JAR
 * unchanged — so lookups like {@code Identifier.of(modId, "icon/...")}
 * miss because the textures are still at {@code assets/{libNamespace}/...}
 * on the classpath. Writing them under the consumer's namespace in the
 * populate output (which {@code processResources} folds into the main
 * source set's resources dir) closes that gap.
 *
 * <p>{@code lang/} is excluded — {@link LibraryLangExtractor} +
 * {@link LangFileMerger} already produces the merged
 * {@code assets/{modId}/lang/} output and re-mirroring would either
 * duplicate or stomp it.
 *
 * <p>First-write-wins on path collisions, matching the
 * {@link org.gradle.api.file.DuplicatesStrategy#EXCLUDE} that the
 * shadow JAR step applies to the same content.
 */
public final class LibraryAssetExtractor {

    private LibraryAssetExtractor() {
    }

    public static void extract(
            Iterable<java.io.File> jarFiles, String libNamespace, String consumerModId, Path outputDir)
            throws IOException {
        String libPrefix = "assets/" + libNamespace + "/";
        Path consumerAssetsRoot = outputDir.resolve("assets").resolve(consumerModId);

        for (java.io.File jarFile : jarFiles) {
            if (!jarFile.isFile()) {
                continue;
            }
            try (FileSystem jarFs = FileSystems.newFileSystem(jarFile.toPath(), (ClassLoader) null)) {
                Path libRoot = jarFs.getPath(libPrefix);
                if (!Files.isDirectory(libRoot)) {
                    continue;
                }
                try (Stream<Path> walk = Files.walk(libRoot)) {
                    for (Path entry : (Iterable<Path>) walk::iterator) {
                        if (!Files.isRegularFile(entry)) {
                            continue;
                        }
                        Path relative = libRoot.relativize(entry);
                        String relString = relative.toString().replace('\\', '/');
                        // lang/ is owned by LangFileMerger — skip to avoid
                        // either duplicating the merged output or stomping
                        // the consumer's overrides with raw library files.
                        if (relString.startsWith("lang/")) {
                            continue;
                        }
                        Path dest = consumerAssetsRoot.resolve(relString);
                        if (Files.exists(dest)) {
                            // First-write-wins. Matches shadow JAR's
                            // EXCLUDE strategy for the same paths.
                            continue;
                        }
                        Files.createDirectories(dest.getParent() == null
                                ? consumerAssetsRoot
                                : dest.getParent());
                        Files.copy(entry, dest);
                    }
                }
            }
        }
    }
}
