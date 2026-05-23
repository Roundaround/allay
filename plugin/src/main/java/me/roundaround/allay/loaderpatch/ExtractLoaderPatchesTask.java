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
 * AL-046 step 1 (SPEC §5.20.1): extract the {@code patches/**}{@code /*.java.patch}
 * tree from a resolved NeoForge or Forge userdev JAR.
 *
 * <h2>Output layout</h2>
 *
 * Files land at {@code <outputDir>/<rel>}, where {@code <rel>} is the
 * entry path inside the userdev JAR with the leading {@code patches/}
 * stripped — so {@code patches/net/minecraft/client/Minecraft.java.patch}
 * becomes {@code <outputDir>/net/minecraft/client/Minecraft.java.patch}.
 * The relative path is the same shape the decompiled-source tree uses
 * (no leading {@code patches/}), which makes {@link ApplyLoaderPatchesTask}'s
 * source-lookup logic trivial.
 *
 * <h2>What's deliberately ignored</h2>
 *
 * The userdev JAR also ships:
 * <ul>
 *   <li>{@code patches.lzma} / {@code joined.lzma} — the LZMA-compressed
 *       binary form of the same diff tree used by ModDevGradle's faster
 *       path. Allay applies source patches directly; the binary form
 *       isn't read by this task.</li>
 *   <li>{@code ats/*.cfg} — access transformers, applied by
 *       {@link ApplyLoaderAccessTransformersTask} in a separate pass
 *       after patched-MC is recompiled.</li>
 *   <li>{@code config.json} — already consumed by
 *       {@link me.roundaround.allay.properties.LoaderUserdevLibrariesValueSource}
 *       at compile-time and by {@link me.roundaround.allay.runs.UserdevRunConfig}
 *       at run-config-resolution time.</li>
 * </ul>
 *
 * <h2>Caching</h2>
 *
 * Output keyed under {@code <gradleUserHome>/caches/allay/loader/{loader}/{loaderVer}/patches/}
 * — shared across every consumer project on the machine that uses the
 * same loader+version pair, same model {@code fetchVersionManifest}
 * et al use for the game cache.
 */
public abstract class ExtractLoaderPatchesTask extends DefaultTask {

    public ExtractLoaderPatchesTask() {
        setGroup("Allay");
        setDescription(
                "Extract the patches/**/*.java.patch tree from the resolved NeoForge or Forge "
                        + "userdev JAR into <gradleUserHome>/caches/allay/loader/{loader}/{loaderVer}/patches/. "
                        + "AL-046 (SPEC §5.20.1).");
    }

    /**
     * The resolved userdev JAR — same artifact
     * {@link me.roundaround.allay.properties.LoaderUserdevLibrariesValueSource}
     * reads its {@code config.json} from. PathSensitivity.NONE matches
     * the convention used by sibling cache-keyed tasks (the per-user
     * cache path is stable; absolute-path fingerprinting would
     * needlessly invalidate CI builds).
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getUserdevJar();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void extract() throws IOException {
        Path outDir = getOutputDirectory().get().getAsFile().toPath();
        Path jarPath = getUserdevJar().get().getAsFile().toPath();

        // Wipe the output directory so a re-run after a loader-version
        // change doesn't leave stale .patch files from the previous
        // version. Gradle's @OutputDirectory contract owns the dir;
        // recreating it from scratch is the cheapest correct behavior.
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
                if (entry.isDirectory() || !name.startsWith("patches/") || !name.endsWith(".java.patch")) {
                    continue;
                }
                String rel = name.substring("patches/".length());
                Path dest = outDir.resolve(rel);
                Files.createDirectories(dest.getParent());
                try (InputStream in = jar.getInputStream(entry)) {
                    Files.copy(in, dest);
                }
                count++;
            }
        }

        getLogger().lifecycle(
                "Allay: extracted {} loader patches from {} into {}",
                count, jarPath.getFileName(), outDir);

        if (count == 0) {
            throw new IOException(
                    "Userdev JAR " + jarPath.getFileName() + " contained no patches/**/*.java.patch entries. "
                            + "This typically means the resolved coordinate doesn't carry source patches "
                            + "(stub version, wrong classifier, or unexpected userdev shape). Check the "
                            + "loader_version in gradle.properties and the userdev classifier resolution.");
        }
    }
}
