package me.roundaround.allay.loaderpatch;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * AL-046 Phase 1.7 prerequisite (SPEC §5.20): pull the
 * {@code ats/*.cfg} access-transformer files out of a resolved
 * NeoForge or Forge {@code -userdev.jar}.
 *
 * <h2>Why this exists</h2>
 *
 * NeoForge and Forge apply source-level ATs to MC's decompiled
 * sources <em>before</em> generating their {@code patches/**} set
 * — so patch context lines reflect AT-modified visibility (e.g.
 * {@code boolean isDown} where Mojang's bytecode emitted
 * {@code private boolean isDown}). Without applying the same ATs
 * to our decompile output, those patches fail to match.
 *
 * <h2>Output</h2>
 *
 * Each {@code ats/<name>.cfg} entry lands at
 * {@code <outputDir>/<name>.cfg}. The matching
 * {@link ApplyLoaderAccessTransformersTask} feeds each file to JST
 * via {@code --access-transformer=<file>} (the flag is repeatable).
 *
 * <h2>Reuse vs. {@link ExtractLoaderPatchesTask}</h2>
 *
 * Could have generalized that task to accept an arbitrary prefix
 * ({@code patches/} vs. {@code ats/}) and entry-name suffix
 * ({@code .java.patch} vs. {@code .cfg}). A dedicated task is
 * clearer at the call site (one explicit registration per concern)
 * and the duplicated code is ~30 lines of straight JAR iteration.
 */
public abstract class ExtractLoaderAccessTransformersTask extends DefaultTask {

    public ExtractLoaderAccessTransformersTask() {
        setGroup("Allay");
        setDescription(
                "Extract the ats/*.cfg access-transformer files from a resolved NeoForge or Forge "
                        + "userdev JAR into <gradleUserHome>/caches/allay/loader/{loader}/{loaderVer}/ats/. "
                        + "AL-046 / SPEC §5.20 Phase 1.7.");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getUserdevJar();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void extract() throws IOException {
        Path outDir = getOutputDirectory().get().getAsFile().toPath();
        Path jarPath = getUserdevJar().get().getAsFile().toPath();

        if (Files.exists(outDir)) {
            try (var stream = Files.walk(outDir)) {
                stream.sorted((a, b) -> b.getNameCount() - a.getNameCount())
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

        int count = 0;
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith("ats/") || !name.endsWith(".cfg")) {
                    continue;
                }
                String rel = name.substring("ats/".length());
                Path dest = outDir.resolve(rel);
                if (dest.getParent() != null) {
                    Files.createDirectories(dest.getParent());
                }
                try (InputStream in = jar.getInputStream(entry)) {
                    Files.copy(in, dest);
                }
                count++;
            }
        }

        getLogger().lifecycle(
                "Allay: extracted {} access-transformer file(s) from {} into {}",
                count, jarPath.getFileName(), outDir);

        // Unlike patches/, ats/ may legitimately be empty (a loader could
        // ship zero ATs). Don't fail on count==0; let downstream tasks
        // no-op gracefully.
    }
}
