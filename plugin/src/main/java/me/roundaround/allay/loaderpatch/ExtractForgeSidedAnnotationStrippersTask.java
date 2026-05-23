package me.roundaround.allay.loaderpatch;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.jar.JarFile;

/**
 * AL-046 Phase 3.6 prerequisite (SPEC §5.20.3): extract the
 * Forge-userdev-declared {@code .sas} side-annotation-stripper
 * config files from the resolved userdev jar.
 *
 * <h2>Output layout</h2>
 *
 * Each declared entry-path lands in {@link #getOutputDirectory()}
 * under its basename (e.g. {@code sas/forge.sas} →
 * {@code <outputDir>/forge.sas}). The matching
 * {@link ApplyForgeSidedAnnotationStrippersTask} feeds each as a
 * separate {@code --data <file>} flag to mergetool.
 *
 * <h2>Empty input</h2>
 *
 * When {@link #getEntryPaths()} is empty (NeoForge userdev, or any
 * loader/version where {@code config.json} omits the {@code sass}
 * field), the task still runs but produces an empty output
 * directory. Downstream
 * {@link ApplyForgeSidedAnnotationStrippersTask} fast-paths to a
 * jar-copy when its AT-file list is empty, so the SAS step is a
 * total no-op for non-Forge loaders without special-casing in the
 * configurator.
 */
public abstract class ExtractForgeSidedAnnotationStrippersTask extends DefaultTask {

    public ExtractForgeSidedAnnotationStrippersTask() {
        setGroup("Allay");
        setDescription(
                "Extract Forge userdev's `.sas` side-annotation-stripper config files. "
                        + "AL-046 / SPEC §5.20.3 (Forge-only; no-op for NeoForge).");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getUserdevJar();

    /**
     * Paths inside the userdev jar to extract. Sourced from userdev
     * {@code config.json}'s {@code sass} array via
     * {@link me.roundaround.allay.properties.LoaderSideAnnotationStrippersValueSource}.
     * Empty list for NeoForge / Forge versions without SAS.
     */
    @Input
    public abstract ListProperty<String> getEntryPaths();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void extract() throws IOException {
        Path outDir = getOutputDirectory().get().getAsFile().toPath();
        Path jarPath = getUserdevJar().get().getAsFile().toPath();
        List<String> entryPaths = getEntryPaths().get();

        // Wipe + recreate so a sass-field change doesn't leave stale
        // .sas files in the output dir.
        if (Files.exists(outDir)) {
            try (Stream<Path> walk = Files.walk(outDir)) {
                walk.sorted((a, b) -> b.getNameCount() - a.getNameCount())
                        .forEach(p -> {
                            try {
                                Files.deleteIfExists(p);
                            } catch (IOException e) {
                                throw new RuntimeException("Failed to clean " + p, e);
                            }
                        });
            }
        }
        Files.createDirectories(outDir);

        if (entryPaths.isEmpty()) {
            getLogger().lifecycle("Allay: no SAS files declared in userdev (NeoForge or Forge-without-SAS)");
            return;
        }

        try (JarFile jar = new JarFile(jarPath.toFile())) {
            for (String entryPath : entryPaths) {
                ZipEntry entry = jar.getEntry(entryPath);
                if (entry == null) {
                    throw new GradleException(
                            "Allay AL-046: SAS entry '" + entryPath + "' declared in userdev "
                                    + "config.json's `sass` array but missing from "
                                    + jarPath.getFileName() + ". Userdev jar is malformed.");
                }
                String basename = entryPath.substring(entryPath.lastIndexOf('/') + 1);
                Path dest = outDir.resolve(basename);
                try (InputStream in = jar.getInputStream(entry)) {
                    Files.copy(in, dest);
                }
            }
        }

        getLogger().lifecycle("Allay: extracted {} SAS config file(s)", entryPaths.size());
    }
}
