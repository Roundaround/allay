package me.roundaround.allay.loaderpatch;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.jar.JarFile;

/**
 * AL-046 Phase 2a (SPEC §5.20.3): extract the LZMA-compressed binary
 * patch archive from a resolved NeoForge or Forge {@code -userdev.jar}.
 *
 * <h2>What's inside</h2>
 *
 * The archive (named {@code patches.lzma} on NeoForge, {@code joined.lzma}
 * on Forge) is a Pack200-compressed JAR of per-class {@code .binpatch}
 * entries (each an XDelta binary diff against the clean Mojang class
 * bytes). The {@code binarypatcher} tool ({@link ApplyBinpatchesTask})
 * handles the format — Allay only needs to surface the file.
 *
 * <h2>Entry path comes from userdev's config.json</h2>
 *
 * NeoForge / Forge declare the archive's path-inside-userdev in
 * {@code config.json}'s {@code binpatches} field (e.g. {@code patches.lzma}).
 * The caller threads that path in via {@link #getEntryPath()}; the task
 * doesn't hardcode either filename.
 *
 * <h2>Output</h2>
 *
 * Single-file output at {@link #getOutputFile()} (typically
 * {@code <loaderCache>/binpatches.lzma}). Single-file rather than
 * directory because the archive is a single self-contained blob the
 * binpatcher tool consumes as-is.
 */
public abstract class ExtractBinpatchesTask extends DefaultTask {

    public ExtractBinpatchesTask() {
        setGroup("Allay");
        setDescription(
                "Extract the binary-patch archive (patches.lzma / joined.lzma) from a resolved "
                        + "NeoForge or Forge userdev JAR. AL-046 / SPEC §5.20.3.");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getUserdevJar();

    /**
     * Path-inside-userdev of the binpatch archive. Read from userdev's
     * {@code config.json} {@code binpatches} field — comes in via
     * {@link me.roundaround.allay.properties.LoaderBinpatcherConfigValueSource}.
     * Typically {@code patches.lzma} (NeoForge) or {@code joined.lzma}
     * (Forge).
     */
    @Input
    public abstract Property<String> getEntryPath();

    @OutputFile
    public abstract RegularFileProperty getOutputFile();

    @TaskAction
    public void extract() throws IOException {
        Path outFile = getOutputFile().get().getAsFile().toPath();
        Path jarPath = getUserdevJar().get().getAsFile().toPath();
        String entryPath = getEntryPath().get();

        Files.createDirectories(outFile.getParent());
        if (Files.exists(outFile)) {
            Files.delete(outFile);
        }

        try (JarFile jar = new JarFile(jarPath.toFile())) {
            ZipEntry entry = jar.getEntry(entryPath);
            if (entry == null) {
                throw new GradleException(
                        "Allay AL-046: binpatches archive '" + entryPath + "' not found inside "
                                + jarPath.getFileName() + ". The loader's userdev config.json "
                                + "declared this path but the entry is missing — userdev jar may "
                                + "be malformed or the field value drifted.");
            }
            try (InputStream in = jar.getInputStream(entry)) {
                Files.copy(in, outFile);
            }
        }

        getLogger().lifecycle(
                "Allay: extracted binpatches archive {} ({} bytes) from {}",
                outFile.getFileName(), Files.size(outFile), jarPath.getFileName());
    }
}
