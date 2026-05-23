package me.roundaround.allay.gamepatch;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/**
 * Produce a patched copy of {@code forge-transformers-{version}.jar}
 * with its
 * {@code META-INF/services/cpw.mods.modlauncher.api.ITransformationService}
 * service file dropped, so ModLauncher's transformation-services scan
 * finds no Forge transformer registration and none of Forge's bytecode
 * transformers ({@code FieldToMethodTransformer},
 * {@code MethodRedirector}) ever run.
 *
 * <h2>Why this exists (the Forge ↔ Mojang version mismatch)</h2>
 *
 * Forge ships source patches that narrow specific Mojang fields from
 * their vanilla access (typically protected) down to {@code private}
 * so {@code FieldToMethodTransformer} can safely redirect all field
 * reads to Forge's hook methods (e.g. {@code FireBlock.fluid} read →
 * {@code FireBlock.getFluid()} call). NeoGradle / ForgeGradle apply
 * those patches when building the dev runtime JAR; Allay deliberately
 * doesn't run a Forge source-patch pipeline (SPEC §6's "no upstream
 * mod-toolchain plugin in Allay"). At runtime the fields stay at their
 * Mojang vanilla access, the transformer's
 * "is the field private and an instance field?" precondition fails,
 * and {@code Bootstrap.bootStrap} crashes with
 * {@code IllegalStateException: Field {name} is not private and an
 * instance field}. Disabling the transformer registration sidesteps
 * the precondition. Trade-off: features that depend on a transformer-
 * installed indirection (Forge fluid hooks, structure modifiers,
 * spawn-target tweaks, etc.) won't observe modifications in dev.
 * Production builds go through {@code shadowJar}, not {@code runClient},
 * so this only affects the dev launch path.
 *
 * <h2>Structural twin of {@link StripNeoForgeCoremodsTask}</h2>
 *
 * NeoForge's coremods live inside a JarJar entry
 * ({@code META-INF/jarjar/net.neoforged.neoforge-coremods-*.jar}) so
 * that task has to walk + rewrite the inner JAR. Forge ships its
 * transformers as a flat JAR directly on the classpath; the strip is
 * the same shape minus the jarjar step. Both tasks pair with a
 * {@code RunConfigConfigurator} JavaExec classpath swap that filters
 * the original artifact out and prepends the patched copy.
 *
 * <h2>Output</h2>
 *
 * {@code {projectDir}/.gradle/allay/loader/forge-transformers-{version}.jar}
 * — sits alongside the other per-loader-subproject cached artifacts
 * Allay's {@code .gradle/allay/loader/} convention houses.
 */
public abstract class StripForgeTransformersTask extends DefaultTask {

    /**
     * Service file inside {@code forge-transformers-{version}.jar}.
     * Removing it unregisters Forge's
     * {@code ForgeModTransformers} ITransformationService impl, which
     * is what registers every Forge bytecode transformer
     * ({@code FieldToMethodTransformer}, {@code MethodRedirector}, the
     * finalize_spawn_targets coremod, etc.) in one shot.
     */
    private static final String TRANSFORMER_SERVICE_FILE =
            "META-INF/services/cpw.mods.modlauncher.api.ITransformationService";

    public StripForgeTransformersTask() {
        setGroup("Allay");
        setDescription(
                "Repack the resolved forge-transformers JAR with its ITransformationService "
                        + "service file dropped so ModLauncher finds no Forge transformer "
                        + "registration. Workaround for the Mojang field-access mismatch — "
                        + "see class javadoc.");
    }

    /**
     * The resolved Forge transformers JAR. Marked {@link PathSensitivity#NONE}
     * because the input path is the Gradle modules cache, which is stable
     * across machines (same pattern as
     * {@link StripNeoForgeCoremodsTask#getNeoForgeUniversalJar()}).
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getForgeTransformersJar();

    @OutputFile
    public abstract RegularFileProperty getPatchedJar();

    @TaskAction
    public void patch() throws IOException {
        Path inputJar = getForgeTransformersJar().get().getAsFile().toPath();
        Path outputJar = getPatchedJar().get().getAsFile().toPath();
        Files.createDirectories(outputJar.getParent());

        int totalEntries = 0;
        boolean removedService = false;

        try (JarInputStream in = new JarInputStream(Files.newInputStream(inputJar))) {
            Manifest manifest = in.getManifest();
            try (JarOutputStream out = manifest == null
                    ? new JarOutputStream(Files.newOutputStream(outputJar))
                    : new JarOutputStream(Files.newOutputStream(outputJar), manifest)) {
                JarEntry entry;
                while ((entry = in.getNextJarEntry()) != null) {
                    totalEntries++;
                    String name = entry.getName();
                    if (name.equals(TRANSFORMER_SERVICE_FILE)) {
                        removedService = true;
                        continue;
                    }
                    // Manifest already written by the manifest-arg constructor; skip
                    // the raw stream's copy to avoid duplicate-entry on close.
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

        getLogger().lifecycle(
                "Allay: rewrote {} ({}removed transformer service, {} total entries) → {}",
                inputJar.getFileName(),
                removedService ? "" : "WARNING: didn't find / ",
                totalEntries,
                outputJar.getFileName());
    }
}
