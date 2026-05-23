package me.roundaround.allay.gamepatch;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/**
 * Produce a patched copy of {@code neoforge-{version}-universal.jar} with
 * the inner {@code META-INF/jarjar/net.neoforged.neoforge-coremods-*.jar}
 * rewritten to drop its
 * {@code META-INF/services/net.neoforged.neoforgespi.transformation.ClassProcessorProvider}
 * service file. Without that service registration FML's
 * {@code ServiceLoader<ClassProcessorProvider>} scan finds zero NeoForge
 * coremods at startup so none of their bytecode transforms run.
 *
 * <h2>Why this exists (the NeoForge ↔ Mojang version mismatch)</h2>
 *
 * NeoForge 26.1.x ships a source patch
 * ({@code patches/net/minecraft/world/level/levelgen/structure/Structure.java.patch}
 * inside the userdev jar) that narrows {@code Structure.settings} from
 * {@code protected final} (Mojang's actual access in 26.1+) to
 * {@code private final} so its {@code ReplaceFieldWithGetterAccess} coremod
 * can redirect all field reads to {@code getModifiedStructureSettings()}.
 * NeoGradle / ModDevGradle apply those patches when building the dev
 * runtime JAR. Allay deliberately does not run a NeoForge source-patch
 * pipeline (SPEC §6 — "no upstream mod-toolchain plugin in Allay"), so
 * the field stays {@code protected} at runtime and the coremod's
 * "is the field private?" precondition fails with
 * {@code IllegalStateException: Field settings ... is not private and an
 * instance field} during {@code Bootstrap.bootStrap}. Disabling the
 * coremods sidesteps the precondition entirely. The trade-off: features
 * that depend on a coremod-installed indirection (e.g. structure
 * modifiers via {@code getModifiedStructureSettings()}) won't observe
 * modifications in dev. Production builds go through {@code shadowJar},
 * not {@code runClient}, so this only affects the dev launch path.
 *
 * <h2>Why patch the JAR instead of overriding the service</h2>
 *
 * Java's {@code ServiceLoader} aggregates every {@code META-INF/services/{intf}}
 * on the classpath — there is no "supersede" semantic. The only way to
 * make FML not see the coremod provider is to remove the service file
 * from the JAR that ships it. Patching the JAR keeps the change inside
 * Allay's dev-cache directory; the original artifact in
 * {@code ~/.gradle/caches/modules-2/} stays untouched.
 *
 * <h2>Output</h2>
 *
 * {@code {projectDir}/.gradle/allay/loader/neoforge-{version}-universal.jar}
 * — per-project (the loader jar is per-loader-subproject and Allay's
 * per-project {@code .gradle/} convention puts loader-specific patched
 * artifacts there).
 */
public abstract class StripNeoForgeCoremodsTask extends DefaultTask {

    /**
     * The inner coremods JAR's expected location prefix (the suffix is
     * the NeoForge version, which we don't pin here — match by prefix
     * so a version bump still hits the same entry).
     */
    private static final String COREMODS_JARJAR_PREFIX =
            "META-INF/jarjar/net.neoforged.neoforge-coremods-";

    /**
     * Service file inside the inner coremods JAR. Removing it disables
     * every NeoForge bytecode coremod (ReplaceFieldWithGetterAccess,
     * ReplaceFieldComparisonWithInstanceOf, MethodRedirector, …) in one
     * shot — they're all registered through one
     * {@code ClassProcessorProvider} implementation
     * ({@code NeoForgeCoreMod}).
     */
    private static final String COREMOD_SERVICE_FILE =
            "META-INF/services/net.neoforged.neoforgespi.transformation.ClassProcessorProvider";

    public StripNeoForgeCoremodsTask() {
        setGroup("Allay");
        setDescription(
                "Repack the resolved neoforge-universal JAR with its inner coremods JAR's "
                        + "ClassProcessorProvider service file dropped so FML's coremod scan "
                        + "finds none of NeoForge's bytecode coremods. Workaround for the "
                        + "Mojang Structure.settings access mismatch — see class javadoc.");
    }

    /**
     * The resolved NeoForge universal JAR. Marked {@link PathSensitivity#NONE}
     * because the input path is the Gradle modules cache, which is stable
     * across machines.
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getNeoForgeUniversalJar();

    @OutputFile
    public abstract RegularFileProperty getPatchedJar();

    @TaskAction
    public void patch() throws IOException {
        Path inputJar = getNeoForgeUniversalJar().get().getAsFile().toPath();
        Path outputJar = getPatchedJar().get().getAsFile().toPath();
        Files.createDirectories(outputJar.getParent());

        int totalEntries = 0;
        int rewrittenInnerJars = 0;

        try (JarInputStream in = new JarInputStream(Files.newInputStream(inputJar))) {
            Manifest manifest = in.getManifest();
            try (JarOutputStream out = manifest == null
                    ? new JarOutputStream(Files.newOutputStream(outputJar))
                    : new JarOutputStream(Files.newOutputStream(outputJar), manifest)) {
                JarEntry entry;
                while ((entry = in.getNextJarEntry()) != null) {
                    totalEntries++;
                    String name = entry.getName();
                    // Manifest already written by the manifest-arg constructor; skip
                    // the raw stream's copy to avoid duplicate-entry on close.
                    if (manifest != null && name.equals("META-INF/MANIFEST.MF")) {
                        continue;
                    }
                    byte[] entryBytes = in.readAllBytes();

                    if (name.startsWith(COREMODS_JARJAR_PREFIX) && name.endsWith(".jar")) {
                        byte[] rewritten = removeServiceFromInnerJar(entryBytes);
                        if (rewritten != null) {
                            entryBytes = rewritten;
                            rewrittenInnerJars++;
                        }
                    }

                    JarEntry copy = new JarEntry(name);
                    if (entry.getLastModifiedTime() != null) {
                        copy.setLastModifiedTime(entry.getLastModifiedTime());
                    }
                    out.putNextEntry(copy);
                    out.write(entryBytes);
                    out.closeEntry();
                }
            }
        }

        getLogger().lifecycle(
                "Allay: rewrote {} inner coremods JAR(s) in {} ({} total entries copied through) → {}",
                rewrittenInnerJars, inputJar.getFileName(), totalEntries, outputJar.getFileName());
    }

    /**
     * Repack {@code innerJarBytes} without the {@link #COREMOD_SERVICE_FILE}
     * entry. Returns {@code null} when the service file wasn't present
     * (the inner jar passes through byte-equivalent).
     */
    private static byte[] removeServiceFromInnerJar(byte[] innerJarBytes) throws IOException {
        // Quick prefilter: skip the rewrite when the entry isn't present
        // — preserves the original bytes (and the original inner-jar
        // checksum NeoForge's JarJar manifest may track).
        boolean hasService;
        try (JarInputStream scan = new JarInputStream(new ByteArrayInputStream(innerJarBytes))) {
            hasService = jarContainsEntry(scan);
        }
        if (!hasService) {
            return null;
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(innerJarBytes.length);
        try (JarInputStream in = new JarInputStream(new ByteArrayInputStream(innerJarBytes))) {
            Manifest manifest = in.getManifest();
            try (JarOutputStream out = manifest == null
                    ? new JarOutputStream(baos)
                    : new JarOutputStream(baos, manifest)) {
                JarEntry entry;
                while ((entry = in.getNextJarEntry()) != null) {
                    String name = entry.getName();
                    if (name.equals(COREMOD_SERVICE_FILE)) {
                        continue;
                    }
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
        return baos.toByteArray();
    }

    private static boolean jarContainsEntry(JarInputStream in) throws IOException {
        JarEntry entry;
        while ((entry = in.getNextJarEntry()) != null) {
            if (entry.getName().equals(COREMOD_SERVICE_FILE)) {
                return true;
            }
        }
        return false;
    }
}
