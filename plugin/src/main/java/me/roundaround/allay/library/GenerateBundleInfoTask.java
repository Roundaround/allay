package me.roundaround.allay.library;

import me.roundaround.allay.config.LibraryBundleConfigurator;
import me.roundaround.allay.dsl.BundledLibraryArtifact;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.util.Util;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;

/**
 * Generates a {@code BundleInfo} class per bundled library — each one
 * injecting the consumer mod's identity into that library's package
 * prefix ({@code {libGroup}.{libId}.gen.BundleInfo}).
 *
 * <p>The class lives under each library's own package because the
 * Shadow JAR step relocates {@code {libGroup}.{libId}.*} to
 * {@code {consumerGroup}.{consumerModId}.{libId}.*}, so library code that
 * reads {@code BundleInfo} via its own package sees the consumer-specific
 * copy after relocation. Without this layout, each bundling consumer
 * would either share a stub or have to override the lookup.
 *
 * <p>Library identities are derived from the resolved {@code libBundle}
 * artifacts' {@link org.gradle.api.artifacts.ModuleVersionIdentifier}s
 * at task execution time — multiple libraries on the bundle produce
 * multiple {@code BundleInfo} classes in distinct packages.
 *
 * <p>Fields emitted per library: {@code GROUP_ID}, {@code MOD_ID},
 * {@code VERSION}, {@code MINECRAFT_VERSION}, {@code FULL_VERSION}.
 * All non-null Strings, private no-arg constructor,
 * {@code @SuppressWarnings("unused")} to avoid bothering consumers
 * about unused fields they don't reference directly.
 */
public abstract class GenerateBundleInfoTask extends DefaultTask {

    public GenerateBundleInfoTask() {
        setGroup("Allay");
        setDescription("Generates one BundleInfo per bundled library, injecting consumer mod identity.");
    }

    @Input public abstract Property<String> getGroupId();
    @Input public abstract Property<String> getModId();
    @Input public abstract Property<String> getModVersion();
    @Input public abstract Property<String> getMinecraftVersion();
    @Input public abstract Property<String> getFullVersion();

    /**
     * Library JAR files — fingerprinted as task inputs so a dep change
     * triggers regeneration. The identity derivation walks the matching
     * {@link #getLibraryArtifacts()} (which carries the
     * {@code group:id} metadata the bare JAR files don't).
     */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getLibraryBundleJars();

    /**
     * Per-artifact {@code (group, artifactId, file)} metadata used to
     * derive each bundled library's identity. {@code @Input}-safe because
     * {@link BundledLibraryArtifact} is a serializable record (Gradle's
     * own {@code ResolvedArtifactResult} isn't, which is why we map down
     * to this lightweight snapshot at the configurator's wiring site).
     */
    @Input
    public abstract SetProperty<BundledLibraryArtifact> getLibraryArtifacts();

    @OutputDirectory public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void generate() throws IOException {
        Path outDir = getOutputDirectory().get().getAsFile().toPath();
        Files.createDirectories(outDir);

        Collection<LibraryIdentity> identities = LibraryBundleConfigurator
                .uniqueIdentities(getLibraryArtifacts().getOrElse(java.util.Set.of()));

        for (LibraryIdentity identity : identities) {
            String fqn = identity.bundleInfoClass();
            int lastDot = fqn.lastIndexOf('.');
            String packageName = fqn.substring(0, lastDot);
            String simpleName = fqn.substring(lastDot + 1);

            Path target = outDir.resolve(Util.namespaceToPath(packageName)).resolve(simpleName + ".java");
            Files.createDirectories(target.getParent());

            StringBuilder src = new StringBuilder();
            src.append("package ").append(packageName).append(";\n\n");
            src.append("import org.jetbrains.annotations.NotNull;\n\n");
            src.append("@SuppressWarnings(\"unused\")\n");
            src.append("public final class ").append(simpleName).append(" {\n");

            appendStringField(src, "GROUP_ID", getGroupId().get());
            appendStringField(src, "MOD_ID", getModId().get());
            appendStringField(src, "VERSION", getModVersion().get());
            appendStringField(src, "MINECRAFT_VERSION", getMinecraftVersion().get());
            appendStringField(src, "FULL_VERSION", getFullVersion().get());

            src.append("    private ").append(simpleName).append("() {}\n");
            src.append("}\n");

            Files.writeString(target, src.toString());
        }
    }

    private static void appendStringField(StringBuilder src, String name, String value) {
        src.append("    @NotNull\n");
        src.append("    public static final String ").append(name)
                .append(" = ").append(quote(value)).append(";\n\n");
    }

    private static String quote(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        out.append('"');
        return out.toString();
    }
}
