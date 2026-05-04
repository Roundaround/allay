package me.roundaround.allay.library;

import me.roundaround.allay.util.Util;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Generates the {@code BundleInfo} class the bundled library reads to
 * discover the consumer mod's identity (SPEC §5.7).
 *
 * <p>The generated class lives under the library's own package prefix
 * ({@link #getBundleInfoFqn()} = {@code {libGroup}.{libId}.gen.BundleInfo})
 * — this is intentional. The Shadow JAR step (Phase 11e) relocates
 * {@code {libGroup}.{libId}.*} to {@code {groupId}.{modId}.{libId}.*},
 * so the library code that reads {@code BundleInfo} via its own package
 * sees the consumer-specific copy after relocation. Without this layout,
 * each bundling consumer would either share a stub or have to override
 * the lookup.
 *
 * <p>Fields emitted: {@code GROUP_ID}, {@code MOD_ID}, {@code VERSION},
 * {@code MINECRAFT_VERSION}, {@code FULL_VERSION}. All non-null Strings,
 * private no-arg constructor, {@code @SuppressWarnings("unused")} to
 * avoid bothering consumers about the unused fields they don't reference
 * directly.
 */
public abstract class GenerateBundleInfoTask extends DefaultTask {

    public GenerateBundleInfoTask() {
        setGroup("Allay");
        setDescription("Generates the BundleInfo class injecting consumer mod identity into the library namespace.");
    }

    /**
     * Fully-qualified class name of the generated type, e.g.
     * {@code me.roundaround.roundalib.gen.BundleInfo}. Threaded in from
     * {@link me.roundaround.allay.dsl.LibraryIdentity#bundleInfoClass()}
     * so changing {@code library.coordinates} flows through here without
     * a hardcoded string.
     */
    @Input public abstract Property<String> getBundleInfoFqn();

    @Input public abstract Property<String> getGroupId();
    @Input public abstract Property<String> getModId();
    @Input public abstract Property<String> getModVersion();
    @Input public abstract Property<String> getMinecraftVersion();
    @Input public abstract Property<String> getFullVersion();

    @OutputDirectory public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void generate() throws IOException {
        Path outDir = getOutputDirectory().get().getAsFile().toPath();
        Files.createDirectories(outDir);

        String fqn = getBundleInfoFqn().get();
        int lastDot = fqn.lastIndexOf('.');
        if (lastDot <= 0 || lastDot == fqn.length() - 1) {
            throw new IllegalStateException(
                    "BundleInfo FQN must be a fully-qualified class name, got: " + fqn);
        }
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
