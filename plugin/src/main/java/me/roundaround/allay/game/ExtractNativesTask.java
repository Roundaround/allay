package me.roundaround.allay.game;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Extracts platform-specific native libraries from the native JARs listed
 * by {@link ResolveGameLibrariesTask} into the per-version natives dir
 * (step 7). The natives dir is then handed to the run config
 * generator as {@code -Djava.library.path}.
 *
 * <p>Skips {@code META-INF/} entries — they're never the {@code .so /
 * .dll / .dylib} files the launcher needs and would clash with the
 * runtime classloader.
 */
public abstract class ExtractNativesTask extends DefaultTask {

    public ExtractNativesTask() {
        setDescription("Extracts native libraries from native JARs into the per-version natives directory.");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getNativeJarsListFile();

    @InputDirectory
    @PathSensitive(PathSensitivity.NONE)
    public abstract DirectoryProperty getLibrariesDirectory();

    @OutputDirectory
    public abstract DirectoryProperty getNativesDirectory();

    @TaskAction
    public void extract() throws IOException {
        Path nativesListPath = getNativeJarsListFile().get().getAsFile().toPath();
        Path libsDir = getLibrariesDirectory().get().getAsFile().toPath();
        Path nativesDir = getNativesDirectory().get().getAsFile().toPath();
        Files.createDirectories(nativesDir);

        List<String> jarPaths = Files.readAllLines(nativesListPath).stream()
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();

        if (jarPaths.isEmpty()) {
            getLogger().lifecycle("No native JARs to extract");
            return;
        }

        int extractedFiles = 0;
        for (String jarPath : jarPaths) {
            Path jarFile = libsDir.resolve(jarPath);
            if (!Files.exists(jarFile)) {
                getLogger().warn("Native JAR not found at {}, skipping", jarFile);
                continue;
            }
            extractedFiles += extractJar(jarFile, nativesDir);
        }

        getLogger().lifecycle("Extracted {} native files from {} JAR(s)", extractedFiles, jarPaths.size());
    }

    private static int extractJar(Path jarFile, Path destDir) throws IOException {
        int count = 0;
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(jarFile))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (name.startsWith("META-INF/")) {
                    continue;
                }

                Path target = destDir.resolve(name);
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                byte[] bytes = zis.readAllBytes();
                // the natives dir is shared by every project; Windows refuses to rewrite a DLL a running game has loaded
                if (Files.exists(target) && Files.size(target) == bytes.length
                        && Arrays.equals(Files.readAllBytes(target), bytes)) {
                    continue;
                }
                Files.write(target, bytes);
                count++;
            }
        }
        return count;
    }
}
