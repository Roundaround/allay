package me.roundaround.allay.library;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/**
 * Copy every {@code libBundle} JAR into the output directory with the
 * active loader's mod manifest entry stripped out — Allay's dev-classpath
 * counterpart to the production shadowJar bundling step that already
 * folds Trove's classes into the consumer JAR and drops the library's
 * loader manifest from that output.
 *
 * <p>The output directory is wired onto {@code runtimeOnly} by
 * {@link me.roundaround.allay.config.LibraryBundleConfigurator} so the
 * stripped JARs are what {@code runClient} / {@code runServer} see. The
 * raw libBundle artifacts stay on {@code compileClasspath} unchanged
 * (consumer source still uses {@code me.roundaround.trove.*} imports
 * directly, so the compiler needs the unmodified class signatures).
 *
 * <h2>Why a regular task instead of a Gradle artifact transform</h2>
 *
 * A {@code TransformAction} would cache per-input-file at the Gradle-user-
 * home level, which is the cleanest end state — multiple consumer projects
 * targeting the same library version reuse one transform output. The
 * attribute-schema setup it requires (a custom {@code artifactType}-style
 * attribute + a default value on the consumer side + a {@code from}/{@code to}
 * variant pair) is substantial scaffolding for what amounts to one
 * file-copy-minus-one-entry per JAR. A regular task does the same work
 * with project-level caching; revisiting if the per-Gradle-user-home cache
 * becomes meaningful is straightforward.
 */
public abstract class StripLibraryLoaderManifestsTask extends DefaultTask {

    public StripLibraryLoaderManifestsTask() {
        setGroup("Allay");
        setDescription(
                "Copy every libBundle JAR into the output directory with the active loader's "
                        + "mod manifest entry stripped. Output is what runClient sees on its "
                        + "runtime classpath instead of the raw libraries.");
    }

    /**
     * The resolved {@code libBundle} JARs. Each one is copied to the
     * output directory with the manifest entry filtered.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getLibraryJars();

    /**
     * JAR-internal path of the loader manifest to strip
     * (e.g. {@code fabric.mod.json}, {@code META-INF/neoforge.mods.toml},
     * {@code META-INF/mods.toml}). Derived from
     * {@link me.roundaround.allay.runs.LoaderProfile#modManifestPath()}.
     */
    @Input
    public abstract Property<String> getManifestPath();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void strip() throws IOException {
        Path outputDir = getOutputDirectory().get().getAsFile().toPath();
        Files.createDirectories(outputDir);
        // Wipe before re-writing so a removed libBundle dep doesn't leave
        // a stale stripped jar behind.
        try (var stream = Files.list(outputDir)) {
            for (Path stale : (Iterable<Path>) stream::iterator) {
                Files.deleteIfExists(stale);
            }
        }

        String manifestPath = getManifestPath().get();
        int stripped = 0;
        int copiedThrough = 0;

        for (File jar : getLibraryJars().getFiles()) {
            if (!jar.isFile() || !jar.getName().endsWith(".jar")) {
                continue;
            }
            Path output = outputDir.resolve(jar.getName());
            boolean removed = copyWithoutEntry(jar.toPath(), output, manifestPath);
            if (removed) {
                stripped++;
            } else {
                copiedThrough++;
            }
        }

        getLogger().lifecycle(
                "Allay: stripped {} libBundle JAR(s) of {}; {} JAR(s) copied through "
                        + "(no matching entry)",
                stripped, manifestPath, copiedThrough);
    }

    /**
     * @return {@code true} when the input jar contained {@code entryToSkip}
     *         and the output is genuinely a stripped version, {@code false}
     *         when the entry wasn't found and the output is byte-equivalent
     *         to the input. The bookkeeping is for the lifecycle log only —
     *         either way the output is written.
     */
    private static boolean copyWithoutEntry(Path input, Path output, String entryToSkip)
            throws IOException {
        boolean foundEntry = false;
        try (JarInputStream in = new JarInputStream(Files.newInputStream(input))) {
            Manifest manifest = in.getManifest();
            try (JarOutputStream out = manifest == null
                    ? new JarOutputStream(Files.newOutputStream(output))
                    : new JarOutputStream(Files.newOutputStream(output), manifest)) {
                JarEntry entry;
                while ((entry = in.getNextJarEntry()) != null) {
                    String name = entry.getName();
                    if (name.equals(entryToSkip)) {
                        foundEntry = true;
                        continue;
                    }
                    // META-INF/MANIFEST.MF was already written by the
                    // manifest-arg constructor; skip the raw stream's copy
                    // to avoid a duplicate-entry exception on close.
                    if (manifest != null && name.equals("META-INF/MANIFEST.MF")) {
                        continue;
                    }
                    JarEntry copy = new JarEntry(name);
                    if (entry.getLastModifiedTime() != null) {
                        copy.setLastModifiedTime(entry.getLastModifiedTime());
                    }
                    out.putNextEntry(copy);
                    in.transferTo(new OutputStream() {
                        @Override public void write(int b) throws IOException { out.write(b); }
                        @Override public void write(byte[] b, int off, int len) throws IOException {
                            out.write(b, off, len);
                        }
                    });
                    out.closeEntry();
                }
            }
        }
        return foundEntry;
    }
}
