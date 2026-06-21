package me.roundaround.allay.loaderpatch;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

/**
 * Extracts the {@code patches/**}{@code /*.java.patch}
 * tree from a resolved NeoForge or Forge userdev JAR.
 *
 * <h2>Output layout</h2>
 *
 * Files land at {@code <outputDir>/<rel>}, where {@code <rel>} is the
 * entry path inside the JAR with the patch-root prefix stripped — so
 * {@code patches/net/minecraft/client/Minecraft.java.patch} becomes
 * {@code <outputDir>/net/minecraft/client/Minecraft.java.patch}. The
 * relative path is the same shape the decompiled-source tree uses (no
 * leading {@code patches/}), which makes {@link ApplyLoaderPatchesTask}'s
 * source-lookup logic trivial.
 *
 * <h2>Which patch root</h2>
 *
 * The prefix to strip is read from the archive's own {@code config.json}
 * rather than hardcoded, because the normalization zips disagree on
 * layout:
 * <ul>
 *   <li>NeoForm + every userdev JAR: a single flat {@code patches/} tree
 *       ({@code data.patches}/top-level {@code patches} = {@code "patches/"}).</li>
 *   <li>Forge's {@code mcp_config}: per-side trees
 *       ({@code patches/client/}, {@code patches/server/},
 *       {@code patches/joined/}) with {@code data.patches} an object keyed
 *       by side. Allay decompiles the MERGED jar (see
 *       {@link me.roundaround.allay.config.SourcesConfigurator}), so the
 *       {@code joined} tree is the matching baseline.</li>
 * </ul>
 * Absent or unrecognized config, the prefix defaults to {@code patches/}
 * (the historical behavior, correct for every loader except Forge's
 * {@code mcp_config}).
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
        setDescription(
                "Extract the patches/**/*.java.patch tree from the resolved NeoForge or Forge "
                        + "userdev JAR into <gradleUserHome>/caches/allay/loader/{loader}/{loaderVer}/patches/. "
                        + "Extract patches/**/*.java.patch from the userdev JAR.");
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
            String prefix = resolvePatchPrefix(jar);
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith(prefix) || !name.endsWith(".java.patch")) {
                    continue;
                }
                String rel = name.substring(prefix.length());
                Path dest = outDir.resolve(rel);
                Files.createDirectories(dest.getParent());
                try (InputStream in = jar.getInputStream(entry)) {
                    Files.copy(in, dest);
                }
                count++;
            }
            getLogger().lifecycle(
                    "Allay: extracted {} loader patches (from {}) from {} into {}",
                    count, prefix, jarPath.getFileName(), outDir);
        }

        if (count == 0) {
            throw new IOException(
                    "Userdev JAR " + jarPath.getFileName() + " contained no patches/**/*.java.patch entries. "
                            + "This typically means the resolved coordinate doesn't carry source patches "
                            + "(stub version, wrong classifier, or unexpected userdev shape). Check the "
                            + "loader_version in gradle.properties and the userdev classifier resolution.");
        }
    }

    /**
     * The patch-root prefix to strip, read from the archive's
     * {@code config.json}. Normalization zips declare it under
     * {@code data.patches} — a string for NeoForm's flat layout, or an
     * object keyed by side for Forge's {@code mcp_config} (we take
     * {@code joined} to match Allay's merged decompile). Userdev JARs
     * declare a top-level {@code patches} string. Defaults to
     * {@code "patches/"} when the config is absent or unrecognized.
     */
    private static String resolvePatchPrefix(JarFile jar) {
        ZipEntry cfg = jar.getEntry("config.json");
        if (cfg == null) {
            return "patches/";
        }
        try (InputStream in = jar.getInputStream(cfg);
             InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            JsonObject data = root.has("data") && root.get("data").isJsonObject()
                    ? root.getAsJsonObject("data") : null;
            if (data != null && data.has("patches")) {
                JsonElement patches = data.get("patches");
                if (patches.isJsonObject()) {
                    JsonObject sides = patches.getAsJsonObject();
                    if (sides.has("joined") && sides.get("joined").isJsonPrimitive()) {
                        return normalizeDir(sides.get("joined").getAsString());
                    }
                } else if (patches.isJsonPrimitive()) {
                    return normalizeDir(patches.getAsString());
                }
            }
            if (root.has("patches") && root.get("patches").isJsonPrimitive()) {
                return normalizeDir(root.get("patches").getAsString());
            }
        } catch (IOException | RuntimeException e) {
            // Best-effort: fall back to the flat default. A real layout
            // mismatch then surfaces in ApplyLoaderPatchesTask's orphan check.
        }
        return "patches/";
    }

    private static String normalizeDir(String raw) {
        if (raw == null || raw.isBlank()) {
            return "patches/";
        }
        return raw.endsWith("/") ? raw : raw + "/";
    }
}
