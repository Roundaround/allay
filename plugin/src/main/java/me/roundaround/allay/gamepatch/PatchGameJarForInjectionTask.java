package me.roundaround.allay.gamepatch;

import me.roundaround.allay.classtweaker.ClassTweaker;
import me.roundaround.allay.classtweaker.ClassTweakerParser;
import me.roundaround.allay.injections.InterfaceInjectionResolver;
import me.roundaround.allay.injections.SourceFileScanner;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFile;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Walks the raw Mojang client JAR and emits a patched JAR with
 * the consumer's interface-injection + class-tweaker directives applied
 * to {@code .class} entries. The patched JAR is what Allay places on
 * the consumer's {@code compileOnly} classpath so consumer code can
 * compile against the modified contracts (widened access, extra
 * interfaces, stripped final). The runtime classpath continues to use
 * the unpatched JAR; the loader handles its own widening at class load.
 *
 * <p>Output path:
 * {@code {projectDir}/.gradle/allay/game/versions/{minecraftVersion}/client.jar}
 * — Loom-convention sibling of {@code genPatchedGameSources}'s
 * {@code client-sources.jar}, per-project because the
 * patches reflect this consumer mod's source tree.
 *
 * <h2>What the patch plan covers</h2>
 *
 * Same scope {@link GameJarPatcher} documents: interface injections
 * from {@code @InjectedInterface} declarations + Class Tweaker
 * directives ({@code accessible}, {@code extendable}, {@code mutable},
 * {@code inject-interface}). {@code extend-enum} is silently skipped
 * (the runtime loader creates the constant at class load; bytecode-
 * level enum extension is deferred).
 *
 * <h2>Loader-patched classes</h2>
 *
 * On NeoForge / Forge the plan is applied on top of the classes the
 * loader's binary patches change, taken from
 * {@link #getLoaderPatchedJar()}: compiling against the merged jar alone
 * would hide every member the loader adds and every signature it changes.
 *
 * <h2>Caching</h2>
 *
 * Gradle's standard task caching covers the {@code @InputFile} /
 * {@code @InputFiles} declarations. The expensive operation is the
 * per-class ASM read+write; passthrough of non-{@code .class} entries
 * and unmatched classes is byte-level. A project with no patches and
 * no loader-patched jar skips the rewrite and copies the JAR file as-is.
 */
public abstract class PatchGameJarForInjectionTask extends DefaultTask {

    public PatchGameJarForInjectionTask() {
        setDescription(
                "Patch the Mojang client JAR with this project's @InjectedInterface declarations "
                        + "and .classtweaker directives. Output is the compile-time view "
                        + "Allay puts on the consumer's compileOnly classpath.");
    }

    /**
     * The merged Minecraft JAR the consumer compiles against — the decompile
     * profile's merge task output.
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getRawClientJar();

    /**
     * Zero or one file: {@link #getRawClientJar()}'s line-mapped twin
     * ({@code linemapGameJar{Profile}} output), patched instead when it exists.
     * A file collection rather than a provider so the choice is made when the
     * task runs — the configuration cache freezes an "is it there yet?"
     * provider at configuration time, which is before a one-shot
     * {@code allaySetup} has produced the jar.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getLinemappedClientJar();

    /**
     * The loader install's patched Minecraft jar (NeoForge / Forge). Every class
     * whose {@link CompileSurface} differs from the merged jar's, plus every class
     * only the loader has, is taken from here, so javac sees the members, access
     * and signatures the loader patches in. Classes the loader leaves alone keep
     * the merged jar's bytes and with them its line mapping.
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    @Optional
    public abstract RegularFileProperty getLoaderPatchedJar();

    /**
     * Java source roots to scan for {@code @InjectedInterface} +
     * {@code @Mixin} declarations. Same input shape as
     * {@code updateInterfaceInjections} and
     * {@code genPatchedGameSources}.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getSourceRoots();

    /**
     * Optional path to the consumer's Class Tweaker source. The
     * configurator wires
     * {@code src/main/resources/{modId}.classtweaker} here when present.
     */
    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    @Optional
    public abstract RegularFileProperty getClassTweakerSource();

    @OutputFile
    public abstract RegularFileProperty getPatchedJar();

    @TaskAction
    public void patch() throws IOException {
        GameJarPatcher.PatchPlan plan = buildPlan();
        Path rawJar = getLinemappedClientJar().filter(File::isFile).getFiles().stream()
                .findFirst()
                .map(File::toPath)
                .orElseGet(() -> getRawClientJar().get().getAsFile().toPath());
        Path outJar = getPatchedJar().get().getAsFile().toPath();
        Files.createDirectories(outJar.getParent());
        File loaderJar = getLoaderPatchedJar().map(RegularFile::getAsFile).getOrNull();

        if (plan.isEmpty() && loaderJar == null) {
            // re-deflating the whole Minecraft jar costs seconds for an identical result
            Files.copy(rawJar, outJar, StandardCopyOption.REPLACE_EXISTING);
            getLogger().lifecycle(
                    "Allay: no @InjectedInterface and no .classtweaker source — copied {} unpatched",
                    rawJar.getFileName());
            return;
        }

        int totalEntries = 0;
        int classEntries = 0;
        int patchedEntries = 0;
        int loaderEntries = 0;

        try (ZipFile loader = loaderJar != null ? new ZipFile(loaderJar) : null;
             JarInputStream in = new JarInputStream(Files.newInputStream(rawJar));
             JarOutputStream out = new JarOutputStream(Files.newOutputStream(outJar))) {
            Set<String> classNames = new HashSet<>();
            JarEntry entry;
            while ((entry = in.getNextJarEntry()) != null) {
                totalEntries++;
                String name = entry.getName();
                JarEntry copy = copyEntry(entry);
                if (name.endsWith(".class")) {
                    classEntries++;
                    classNames.add(name);
                    byte[] original = in.readAllBytes();
                    ZipEntry loaderEntry = loader != null ? loader.getEntry(name) : null;
                    if (loaderEntry != null) {
                        byte[] loaderClass = readEntry(loader, loaderEntry);
                        if (!CompileSurface.same(original, loaderClass)) {
                            original = loaderClass;
                            loaderEntries++;
                        }
                    }
                    if (writeClass(out, copy, original, plan)) {
                        patchedEntries++;
                    }
                } else {
                    out.putNextEntry(copy);
                    in.transferTo(asOutputStream(out));
                    out.closeEntry();
                }
            }
            if (loader != null) {
                for (ZipEntry loaderEntry : Collections.list(loader.entries())) {
                    String name = loaderEntry.getName();
                    if (name.endsWith(".class") && !classNames.contains(name)) {
                        totalEntries++;
                        classEntries++;
                        loaderEntries++;
                        if (writeClass(out, copyEntry(loaderEntry), readEntry(loader, loaderEntry), plan)) {
                            patchedEntries++;
                        }
                    }
                }
            }
        }

        if (loaderJar != null) {
            getLogger().lifecycle("Allay: took {} loader-patched classes from {}",
                    loaderEntries, loaderJar.getName());
        }
        getLogger().lifecycle(
                "Allay: patched {} of {} .class entries ({} total entries) — wrote {}",
                patchedEntries, classEntries, totalEntries, outJar.getFileName());
    }

    /** Writes {@code classBytes} with the plan applied; true when the plan changed it. */
    private static boolean writeClass(JarOutputStream out, JarEntry entry, byte[] classBytes,
                                      GameJarPatcher.PatchPlan plan) throws IOException {
        byte[] patched = GameJarPatcher.patch(classBytes, plan);
        out.putNextEntry(entry);
        out.write(patched);
        out.closeEntry();
        return patched != classBytes;
    }

    private static byte[] readEntry(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    /**
     * Same scan + parse pipeline {@code genPatchedGameSources} uses.
     * Failures in either input fail the task loudly — a
     * half-patched JAR with subtly different signatures would be
     * pernicious to debug.
     */
    private GameJarPatcher.PatchPlan buildPlan() throws IOException {
        List<SourceFileScanner.ScanResult> scanned = new ArrayList<>();
        for (java.io.File srcDir : getSourceRoots().getFiles()) {
            if (!srcDir.isDirectory()) continue;
            try (Stream<Path> walk = Files.walk(srcDir.toPath())) {
                for (Path file : (Iterable<Path>) walk::iterator) {
                    if (!Files.isRegularFile(file) || !file.toString().endsWith(".java")) {
                        continue;
                    }
                    String content = Files.readString(file, StandardCharsets.UTF_8);
                    scanned.add(SourceFileScanner.scan(content));
                }
            }
        }
        TreeMap<String, TreeSet<String>> resolved = InterfaceInjectionResolver.resolve(scanned);

        ClassTweaker tweaker = null;
        if (getClassTweakerSource().isPresent()) {
            Path source = getClassTweakerSource().get().getAsFile().toPath();
            if (Files.isRegularFile(source)) {
                tweaker = ClassTweakerParser.parse(Files.readString(source, StandardCharsets.UTF_8));
            }
        }

        Map<String, Set<String>> normalized = new LinkedHashMap<>();
        for (var e : resolved.entrySet()) {
            normalized.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
        }
        return GameJarPatcher.plan(normalized, tweaker);
    }

    /**
     * Copy a {@link JarEntry}'s metadata without size/CRC — the writer
     * recomputes them, so we let it. Same approach
     * {@code GenPatchedGameSourcesTask} takes.
     */
    private static JarEntry copyEntry(ZipEntry src) {
        JarEntry out = new JarEntry(src.getName());
        if (src.getLastModifiedTime() != null) {
            out.setLastModifiedTime(src.getLastModifiedTime());
        }
        if (src.getComment() != null) {
            out.setComment(src.getComment());
        }
        return out;
    }

    /**
     * {@link InputStream#transferTo(OutputStream)} closes the
     * underlying output on completion. {@link JarOutputStream} treats
     * close as "finish the archive" — we don't want that mid-walk, so
     * wrap to suppress.
     */
    private static OutputStream asOutputStream(JarOutputStream jos) {
        return new OutputStream() {
            @Override public void write(int b) throws IOException { jos.write(b); }
            @Override public void write(byte[] b, int off, int len) throws IOException {
                jos.write(b, off, len);
            }
        };
    }
}
