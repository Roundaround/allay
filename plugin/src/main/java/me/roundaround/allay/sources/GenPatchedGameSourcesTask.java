package me.roundaround.allay.sources;

import me.roundaround.allay.classtweaker.ClassTweaker;
import me.roundaround.allay.classtweaker.ClassTweakerParser;
import me.roundaround.allay.injections.InterfaceInjectionResolver;
import me.roundaround.allay.injections.SourceFileScanner;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * AL-012: take the raw decompiled MC sources from AL-011's shared cache
 * and produce a project-local patched copy that reflects the consumer's
 * interface injections and Class Tweaker directives.
 *
 * <p>Output path:
 * {@code {projectDir}/.gradle/allay/sources/{minecraftVersion}/client-patched-sources.jar}.
 * Project-local because the patches are derived from THIS project's
 * source tree (every consumer's mod has different injections / class
 * tweakers), and the JAR is intended as the consumer's IDE source
 * attachment.
 *
 * <h2>What gets patched</h2>
 *
 * <ul>
 *   <li>Java-source-level {@code @InjectedInterface} + {@code @Mixin}
 *       declarations — resolved via the same
 *       {@link InterfaceInjectionResolver} {@code updateInterfaceInjections}
 *       uses, so the patch matches what the runtime will see.</li>
 *   <li>The consumer's {@code .classtweaker} source (when present at
 *       {@code src/main/resources/{modId}.classtweaker}) — visibility
 *       widening, final stripping, interface injection, and an
 *       informational comment for {@code extend-enum}.</li>
 * </ul>
 *
 * <p>Library-bundled tweakers / library-bundled
 * {@code @InjectedInterface} declarations are <strong>not</strong>
 * applied to the patched sources view: a consumer typically only
 * cares about IDE navigation against vanilla classes for their OWN
 * declared edits, and the library tweakers are documented at the
 * library's own published source jar.
 *
 * <h2>Best-effort</h2>
 *
 * The patcher in {@link JavaSourcePatcher} is regex-based. Failures to
 * locate a target (e.g. an obfuscation-survivor synthetic class) skip
 * the patch silently — the file lands in the output JAR unmodified so
 * the IDE still has SOMETHING to navigate into.
 */
public abstract class GenPatchedGameSourcesTask extends DefaultTask {

    public GenPatchedGameSourcesTask() {
        setDescription(
                "Patch AL-011's raw MC sources with this project's @InjectedInterface "
                        + "declarations and Class Tweaker directives; write the result to the "
                        + "project-local sources cache. AL-012.");
        getStripDistMarkerAnnotations().convention(true);
    }

    /**
     * The raw decompiled sources JAR from {@code genGameSources}
     * (AL-011). Treated as immutable input — the patcher copies through
     * every entry, modifying only the .java files that match a planned
     * edit.
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getRawSourcesJar();

    /**
     * Java source roots to scan for {@code @InjectedInterface} +
     * {@code @Mixin} declarations. Same input shape as
     * {@code updateInterfaceInjections}'s {@code sourceRoots}.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getSourceRoots();

    /**
     * Optional path to the consumer's Class Tweaker source file. The
     * configurator threads {@code src/main/resources/{modId}.classtweaker}
     * here when present.
     */
    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    @Optional
    public abstract RegularFileProperty getClassTweakerSource();

    /**
     * When true, strip {@code @OnlyIn} annotations and their
     * {@code net.neoforged.api.distmarker} imports from the output.
     * The shared {@code genGameSources} decompile inserts these via
     * the NeoForged Vineflower plugin (needed for the loader-patch
     * pipeline's context lines), but they reference NeoForge-specific
     * classes that don't resolve on Fabric or Forge classpaths.
     * Convention is true (strip); NeoForge subprojects can set false.
     */
    @Input
    public abstract Property<Boolean> getStripDistMarkerAnnotations();

    @OutputFile
    public abstract RegularFileProperty getPatchedSourcesJar();

    /**
     * Sidecar dir that records, in text form, every (target →
     * interface) edge + every Class Tweaker entry the patcher applied.
     * Useful for the consumer to diff against the manifest the runtime
     * will read.
     */
    @OutputDirectory
    public abstract DirectoryProperty getReportDir();

    @TaskAction
    public void patch() throws IOException {
        JavaSourcePatcher.PatchPlan plan = buildPlan();
        Path rawJar = getRawSourcesJar().get().getAsFile().toPath();
        Path outJar = getPatchedSourcesJar().get().getAsFile().toPath();
        boolean stripDistMarker = getStripDistMarkerAnnotations().get();
        Files.createDirectories(outJar.getParent());

        int totalEntries = 0;
        int javaEntries = 0;
        int patchedEntries = 0;

        try (JarInputStream in = new JarInputStream(Files.newInputStream(rawJar));
             JarOutputStream out = new JarOutputStream(Files.newOutputStream(outJar))) {
            JarEntry entry;
            while ((entry = in.getNextJarEntry()) != null) {
                totalEntries++;
                String name = entry.getName();
                if (name.endsWith(".java")) {
                    javaEntries++;
                    byte[] original = in.readAllBytes();
                    String fqn = fqnOf(name);
                    String source = new String(original, StandardCharsets.UTF_8);
                    String patched = JavaSourcePatcher.patch(fqn, source, plan);
                    if (stripDistMarker) {
                        patched = stripDistMarkerAnnotations(patched);
                    }
                    JarEntry copy = copyEntry(entry);
                    out.putNextEntry(copy);
                    byte[] bytes;
                    if (patched.equals(source)) {
                        bytes = original;
                    } else {
                        bytes = patched.getBytes(StandardCharsets.UTF_8);
                        patchedEntries++;
                    }
                    out.write(bytes);
                    out.closeEntry();
                } else {
                    JarEntry copy = copyEntry(entry);
                    out.putNextEntry(copy);
                    in.transferTo(asOutputStream(out));
                    out.closeEntry();
                }
            }
        }

        getLogger().lifecycle(
                "Allay: patched {} of {} .java entries ({} total entries) — wrote {}",
                patchedEntries, javaEntries, totalEntries, outJar.getFileName());

        writeReport(plan, patchedEntries);
    }

    /**
     * Build the per-target edit plan by scanning source files for
     * interface injections AND (when present) parsing the consumer's
     * Class Tweaker source. Errors in either input fail the task
     * loudly — a half-patched sources JAR would silently hide
     * misconfiguration.
     */
    private JavaSourcePatcher.PatchPlan buildPlan() throws IOException {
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
            normalized.put(e.getKey(), new java.util.LinkedHashSet<>(e.getValue()));
        }
        return JavaSourcePatcher.plan(normalized, tweaker);
    }

    /**
     * Write a small text sidecar listing the planned edits. Lives at
     * {@code {reportDir}/patched-sources.txt} so the consumer can
     * compare it against the source manifest.
     */
    private void writeReport(JavaSourcePatcher.PatchPlan plan, int patchedEntries) throws IOException {
        Path dir = getReportDir().get().getAsFile().toPath();
        Files.createDirectories(dir);
        StringBuilder sb = new StringBuilder();
        sb.append("AL-012 patch plan summary\n");
        sb.append("=========================\n\n");
        sb.append("Patched .java entries: ").append(patchedEntries).append("\n");
        sb.append("Targeted classes:      ").append(plan.targetedClasses().size()).append("\n\n");
        sb.append("Interface injections (target → interfaces):\n");
        var injects = plan.injectedInterfacesByTarget();
        if (injects.isEmpty()) {
            sb.append("  (none)\n");
        } else {
            Set<String> sortedKeys = new TreeSet<>(injects.keySet());
            for (String key : sortedKeys) {
                sb.append("  ").append(key).append(" -> ").append(injects.get(key)).append("\n");
            }
        }
        sb.append("\nClass Tweaker entries by owner:\n");
        var tweakers = plan.tweakerEntriesByOwner();
        if (tweakers.isEmpty()) {
            sb.append("  (none)\n");
        } else {
            Set<String> sortedOwners = new TreeSet<>(tweakers.keySet());
            for (String owner : sortedOwners) {
                sb.append("  ").append(owner).append(":\n");
                for (ClassTweaker.Entry entry : tweakers.get(owner)) {
                    sb.append("    ").append(entry.directive()).append(" ")
                            .append(entry.target()).append("\n");
                }
            }
        }
        Files.writeString(dir.resolve("patched-sources.txt"), sb.toString(), StandardCharsets.UTF_8);
    }

    /**
     * Translate a JAR entry path ({@code a/b/Foo.java}) to the dotted
     * FQN of its top-level class ({@code a.b.Foo}). Nested classes get
     * their own .java files in Vineflower output ({@code Foo$Bar.java});
     * we collapse to the top-level by stripping the {@code $...}
     * suffix because the consumer's edits target outer classes.
     */
    private static String fqnOf(String jarPath) {
        String dotted = jarPath.replace('/', '.');
        if (dotted.endsWith(".java")) {
            dotted = dotted.substring(0, dotted.length() - ".java".length());
        }
        int dollar = dotted.indexOf('$');
        if (dollar >= 0) {
            dotted = dotted.substring(0, dollar);
        }
        return dotted;
    }

    /**
     * Copy a {@link JarEntry}'s metadata into a fresh entry. JarOutputStream
     * recomputes size + crc on write, so we deliberately don't carry those
     * over — letting the writer compute them avoids the "invalid entry size"
     * error path when our patched content has a different byte count than
     * the original.
     */
    private static JarEntry copyEntry(JarEntry src) {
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
     * Adapter so {@link InputStream#transferTo(OutputStream)} can write
     * into a {@link JarOutputStream} without committing the entry on
     * close. We close entries explicitly via {@code closeEntry()}.
     */
    private static OutputStream asOutputStream(JarOutputStream jos) {
        return new OutputStream() {
            @Override public void write(int b) throws IOException { jos.write(b); }
            @Override public void write(byte[] b, int off, int len) throws IOException {
                jos.write(b, off, len);
            }
        };
    }

    private static final Pattern DIST_MARKER_IMPORT = Pattern.compile(
            "^import net\\.neoforged\\.api\\.distmarker\\.[A-Za-z]+;\\n", Pattern.MULTILINE);
    private static final Pattern ONLY_IN_ANNOTATION = Pattern.compile(
            "^[ \\t]*@OnlyIn\\([^)]*\\)\\n", Pattern.MULTILINE);

    private static String stripDistMarkerAnnotations(String source) {
        source = DIST_MARKER_IMPORT.matcher(source).replaceAll("");
        source = ONLY_IN_ANNOTATION.matcher(source).replaceAll("");
        return source;
    }
}
