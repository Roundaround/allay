package me.roundaround.allay.loaderpatch;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;

import javax.inject.Inject;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * AL-046 Phase 2b (SPEC §5.20.3): apply NeoForge / Forge binary
 * patches to the unpatched merged Mojang client+server jar, then
 * fold in unpatched classes (mirror of NFRT's
 * {@code CopyUnpatchedClassesAction}).
 *
 * <h2>Two-step task</h2>
 *
 * <ol>
 *   <li><strong>Run binarypatcher.</strong> Fork a JVM with the tool's
 *       fatjar on the classpath. Args come straight from userdev's
 *       {@code binpatcher.args} array, with the
 *       {@code {clean}} / {@code {patch}} / {@code {output}}
 *       placeholders substituted for the resolved file paths.
 *       Binarypatcher writes a JAR containing only the classes it
 *       patched.</li>
 *   <li><strong>Copy unpatched classes through.</strong> Walk the
 *       merged input jar; for every {@code .class} entry NOT already
 *       in binarypatcher's output, copy it across. This is the same
 *       behavior NFRT's {@link
 *       net.neoforged.neoform.runtime.actions.CopyUnpatchedClassesAction
 *       CopyUnpatchedClassesAction} provides.</li>
 * </ol>
 *
 * <h2>Tool resolution</h2>
 *
 * The {@code binarypatcher} coord comes from userdev's
 * {@code binpatcher.version} field (e.g.
 * {@code net.neoforged.installertools:binarypatcher:4.0.12:fatjar}).
 * The caller resolves the coord through a detached configuration
 * (mirror of how {@code installertools} / {@code jst} / {@code vineflower}
 * are resolved) and threads the resolved classpath in via
 * {@link #getBinarypatcherClasspath()}.
 *
 * <h2>Output</h2>
 *
 * Single JAR at {@link #getOutputJar()} containing binpatched classes
 * + unpatched-passthrough classes + the merged jar's non-class
 * resources. This is the input to the bytecode-AT step (Phase 2c) and
 * eventually the {@code runtimeOnly} carve-out for NeoForge / Forge.
 */
public abstract class ApplyBinpatchesTask extends DefaultTask {

    // Binarypatcher CLI main class is read at task time from the
    // resolved fatjar's META-INF/MANIFEST.MF Main-Class attribute.
    // NeoForge ships `net.neoforged.binarypatcher.ConsoleTool` (its
    // own 4.0.x line forked from MinecraftForge's tool); Forge ships
    // `net.minecraftforge.binarypatcher.ConsoleTool` (the original
    // 1.x line). Both bundles declare Main-Class in the JAR manifest,
    // so the lookup avoids per-loader hardcoding.

    public ApplyBinpatchesTask() {
        setGroup("Allay");
        setDescription(
                "Apply NeoForge / Forge binary patches to the unpatched merged MC jar and fold "
                        + "in unpatched classes. AL-046 / SPEC §5.20.3.");
    }

    /**
     * Unpatched merged client+server jar from
     * {@link me.roundaround.allay.game.MergeMinecraftJarsTask}. Substituted for the
     * {@code {clean}} placeholder in {@link #getArgs()}.
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getCleanJar();

    /**
     * Binpatch archive ({@code patches.lzma} / {@code joined.lzma})
     * from {@link ExtractBinpatchesTask}. Substituted for the
     * {@code {patch}} placeholder in {@link #getArgs()}.
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getPatchesFile();

    /**
     * Binarypatcher argument template, exactly as the userdev's
     * {@code binpatcher.args} array declares. Allay substitutes
     * {@code {clean}}, {@code {patch}}, and {@code {output}} at task
     * time for the corresponding paths.
     */
    @Input
    public abstract ListProperty<String> getArgs();

    @Classpath
    public abstract ConfigurableFileCollection getBinarypatcherClasspath();

    @OutputFile
    public abstract RegularFileProperty getOutputJar();

    @Inject
    public abstract ExecOperations getExecOperations();

    @TaskAction
    public void apply() throws IOException {
        Path cleanJar = getCleanJar().get().getAsFile().toPath();
        Path patches = getPatchesFile().get().getAsFile().toPath();
        Path outJar = getOutputJar().get().getAsFile().toPath();
        Files.createDirectories(outJar.getParent());

        if (Files.exists(outJar)) {
            Files.delete(outJar);
        }

        // Run binarypatcher into a sibling intermediate JAR; we then
        // splice unpatched classes from cleanJar to produce the final
        // outJar. Two-step to keep each subprocess's responsibility
        // narrow and the intermediate available for debugging.
        Path binpatchedOnly = outJar.resolveSibling(outJar.getFileName().toString().replace(".jar", "-binpatched-only.jar"));
        if (Files.exists(binpatchedOnly)) {
            Files.delete(binpatchedOnly);
        }

        List<String> args = new ArrayList<>(getArgs().get().size());
        for (String tmpl : getArgs().get()) {
            args.add(substitutePlaceholders(tmpl, cleanJar, patches, binpatchedOnly));
        }

        String mainClass = resolveMainClass();

        getLogger().lifecycle(
                "Allay: running binarypatcher ({}) with {} bytes of patches against {}",
                mainClass, Files.size(patches), cleanJar.getFileName());

        getExecOperations().javaexec(spec -> {
            spec.classpath(getBinarypatcherClasspath());
            spec.getMainClass().set(mainClass);
            spec.args(args);
            // Binarypatcher loads the whole patch archive into memory
            // for the patch table; modest heap suffices for MC-scale
            // sets but bump if a future loader ships a larger one.
            spec.jvmArgs("-Xmx1g");
        });

        if (!Files.exists(binpatchedOnly)) {
            throw new GradleException(
                    "Allay AL-046: binarypatcher completed but did not write "
                            + binpatchedOnly + " — check the build log for tool errors.");
        }

        // Step 2: fold in unpatched classes. CopyUnpatchedClassesAction
        // equivalent.
        copyUnpatchedClasses(binpatchedOnly, cleanJar, outJar);

        getLogger().lifecycle(
                "Allay: wrote binpatched + unpatched-merged MC jar ({} bytes)",
                Files.size(outJar));
    }

    /**
     * Find the binarypatcher fatjar in the resolved classpath and
     * read its {@code Main-Class} attribute. The classpath is expected
     * to contain exactly one fatjar (the {@code :fatjar}-classifier
     * artifact); fall back to the first JAR whose manifest declares a
     * Main-Class if a future tool packaging changes the convention.
     */
    private String resolveMainClass() throws IOException {
        for (java.io.File f : getBinarypatcherClasspath().getFiles()) {
            if (!f.getName().endsWith(".jar")) {
                continue;
            }
            try (JarFile jar = new JarFile(f)) {
                Manifest manifest = jar.getManifest();
                if (manifest == null) continue;
                String mc = manifest.getMainAttributes().getValue("Main-Class");
                if (mc != null && !mc.isBlank()) {
                    return mc;
                }
            }
        }
        throw new GradleException(
                "Allay AL-046: could not resolve binarypatcher Main-Class from any JAR on the "
                        + "binarypatcher classpath. The resolved coord should be a :fatjar with a "
                        + "Main-Class manifest attribute (e.g. net.neoforged.binarypatcher.ConsoleTool "
                        + "for NeoForge's fork or net.minecraftforge.binarypatcher.ConsoleTool for "
                        + "Forge's original).");
    }

    private static String substitutePlaceholders(String tmpl, Path clean, Path patch, Path output) {
        return tmpl
                .replace("{clean}", clean.toAbsolutePath().toString())
                .replace("{patch}", patch.toAbsolutePath().toString())
                .replace("{output}", output.toAbsolutePath().toString());
    }

    /**
     * Mirror-but-extension of NFRT's {@code CopyUnpatchedClassesAction}:
     * copy every entry from the binpatched jar into the output, then for
     * each entry in the clean jar that's NOT already in the binpatched
     * output, copy it too. NFRT only copies {@code .class} entries
     * here (resources flow through a separate per-artifact path in
     * NFRT's task graph); Allay's runtime jar IS the final runtime
     * artifact — Forge's launch handler picks it up via
     * {@code findJarOnClasspath("client-extra")} and expects MC's
     * non-class resources (lang JSONs, assets, data packs) to live
     * inside it. So Allay folds non-class entries through too. Skipping
     * them produced an NPE at {@code Language.loadDefault} on Forge
     * launch because {@code en_us.json} was nowhere on the classpath.
     */
    private static void copyUnpatchedClasses(Path binpatchedOnly, Path cleanJar, Path outJar)
            throws IOException {
        Set<String> patchedNames = new HashSet<>();
        try (var os = new ZipOutputStream(
                new BufferedOutputStream(Files.newOutputStream(outJar)))) {
            try (var in = new ZipInputStream(
                    new BufferedInputStream(Files.newInputStream(binpatchedOnly)))) {
                for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                    patchedNames.add(entry.getName());
                    // Copy with a fresh entry to let the writer recompute
                    // sizes / CRCs (the binpatcher output's compressed
                    // bytes don't carry uncompressed-side metadata we
                    // need to preserve).
                    ZipEntry copy = new ZipEntry(entry.getName());
                    if (entry.getLastModifiedTime() != null) {
                        copy.setLastModifiedTime(entry.getLastModifiedTime());
                    }
                    os.putNextEntry(copy);
                    in.transferTo(os);
                    os.closeEntry();
                }
            }
            try (var in = new ZipInputStream(
                    new BufferedInputStream(Files.newInputStream(cleanJar)))) {
                for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                    if (entry.isDirectory()) {
                        continue;
                    }
                    if (patchedNames.contains(entry.getName())) {
                        continue;
                    }
                    ZipEntry copy = new ZipEntry(entry.getName());
                    if (entry.getLastModifiedTime() != null) {
                        copy.setLastModifiedTime(entry.getLastModifiedTime());
                    }
                    os.putNextEntry(copy);
                    in.transferTo(os);
                    os.closeEntry();
                }
            }
        }
    }
}
