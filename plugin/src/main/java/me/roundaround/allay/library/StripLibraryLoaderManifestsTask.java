package me.roundaround.allay.library;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.jar.Attributes;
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

    /**
     * Fully-qualified class names of {@code BundleInfo} stubs that this
     * task should also strip from each library JAR. The consumer's
     * exploded {@code build/classes/.../{pkg}/BundleInfo.class} carries
     * the consumer-specific values (group, modId, version, mc version);
     * the library JAR ships a stub at the same FQN as a compile-time
     * holder for library code that imports it. Both end up on the dev
     * runtime classpath — fine on Fabric's flat classloader, but Forge's
     * JPMS auto-module setup sees two modules exporting the same package
     * and bails with a {@code ResolutionException}. Stripping the stubs
     * here removes the duplicate; consumer code at runtime resolves to
     * its own generated copy.
     *
     * <p>Values are dotted FQNs (e.g. {@code me.roundaround.trove.gen.BundleInfo});
     * the task also strips any nested classes
     * ({@code me.roundaround.trove.gen.BundleInfo$X.class}).
     * Empty default — fed by
     * {@link me.roundaround.allay.config.LibraryBundleConfigurator} from
     * the resolved {@code libBundle} library identities at task wiring time.
     */
    @Input
    public abstract SetProperty<String> getGeneratedClassFqns();

    /**
     * Optional value to stamp into each library JAR's MANIFEST.MF main
     * attributes as {@code FMLModType: <value>}. Forge uses this
     * attribute to decide which classloader layer to put a JAR in.
     * Libraries with no value default to "treat as a JPMS auto-module
     * in a separate classloader from the GAME layer," which trips
     * {@code LinkageError: loader constraint violation} when the
     * library references types Forge defines in the GAME-layer
     * classloader (event-bus, registries, etc.) because two layers
     * end up with disjoint copies of the same Class objects.
     *
     * <p>Canonical value for libraries used by mods: {@code GAMELIBRARY}
     * — same value {@code mixinextras-forge} declares for the same
     * reason. Wired in by
     * {@link me.roundaround.allay.config.LibraryBundleConfigurator} only when
     * {@code activeLoader == FORGE}; NeoForge / Fabric / Quilt don't
     * suffer the loader-constraint issue at runtime and leave this
     * unset.
     */
    @Input
    @Optional
    public abstract Property<String> getFmlModType();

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
        Set<String> classEntries = toClassEntrySet(getGeneratedClassFqns().getOrElse(Set.of()));
        Set<String> classPrefixes = toClassPrefixSet(getGeneratedClassFqns().getOrElse(Set.of()));
        String fmlModType = getFmlModType().getOrNull();
        int manifestStripped = 0;
        int classStripped = 0;
        int copiedThrough = 0;

        for (File jar : getLibraryJars().getFiles()) {
            if (!jar.isFile() || !jar.getName().endsWith(".jar")) {
                continue;
            }
            Path output = outputDir.resolve(jar.getName());
            StripResult result = stripJar(jar.toPath(), output, manifestPath, classEntries, classPrefixes, fmlModType);
            if (result.removedManifest) {
                manifestStripped++;
            }
            classStripped += result.removedClassCount;
            if (!result.removedManifest && result.removedClassCount == 0) {
                copiedThrough++;
            }
        }

        getLogger().lifecycle(
                "Allay: stripped {} libBundle JAR(s) of {}; stripped {} generated stub class entries; "
                        + "{} JAR(s) copied through (no matching entry)",
                manifestStripped, manifestPath, classStripped, copiedThrough);
    }

    /**
     * Convert dotted FQNs to JAR-entry names with {@code .class}.
     * {@code me.roundaround.trove.gen.BundleInfo} →
     * {@code me/roundaround/trove/gen/BundleInfo.class}.
     */
    private static Set<String> toClassEntrySet(Set<String> fqns) {
        Set<String> out = new LinkedHashSet<>();
        for (String fqn : fqns) {
            out.add(fqn.replace('.', '/') + ".class");
        }
        return out;
    }

    /**
     * Convert dotted FQNs to nested-class entry prefixes — entries
     * matching {@code {prefix}$*.class} are nested classes of the
     * named outer class and get stripped alongside it.
     */
    private static Set<String> toClassPrefixSet(Set<String> fqns) {
        Set<String> out = new LinkedHashSet<>();
        for (String fqn : fqns) {
            out.add(fqn.replace('.', '/') + "$");
        }
        return out;
    }

    private record StripResult(boolean removedManifest, int removedClassCount) {}

    private static StripResult stripJar(
            Path input,
            Path output,
            String manifestEntryToSkip,
            Set<String> classEntriesToSkip,
            Set<String> classPrefixesToSkip,
            String fmlModType) throws IOException {
        boolean foundManifest = false;
        int removedClasses = 0;
        try (JarInputStream in = new JarInputStream(Files.newInputStream(input))) {
            Manifest manifest = in.getManifest();
            if (fmlModType != null && !fmlModType.isBlank()) {
                // Stamp FMLModType into the main attributes of the
                // outgoing manifest. Forge's BootstrapLauncher reads
                // this to route the JAR into the GAME-layer classloader
                // alongside mods (sharing event-bus / registry Class
                // objects) rather than as a separate auto-module.
                if (manifest == null) {
                    manifest = new Manifest();
                    manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
                }
                manifest.getMainAttributes().putValue("FMLModType", fmlModType);
            }
            try (JarOutputStream out = manifest == null
                    ? new JarOutputStream(Files.newOutputStream(output))
                    : new JarOutputStream(Files.newOutputStream(output), manifest)) {
                JarEntry entry;
                while ((entry = in.getNextJarEntry()) != null) {
                    String name = entry.getName();
                    if (name.equals(manifestEntryToSkip)) {
                        foundManifest = true;
                        continue;
                    }
                    if (classEntriesToSkip.contains(name) || matchesNestedClass(name, classPrefixesToSkip)) {
                        removedClasses++;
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
        return new StripResult(foundManifest, removedClasses);
    }

    private static boolean matchesNestedClass(String entryName, Set<String> prefixes) {
        if (!entryName.endsWith(".class")) {
            return false;
        }
        for (String prefix : prefixes) {
            if (entryName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
