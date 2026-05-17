package me.roundaround.allay.constants;

import me.roundaround.allay.util.Util;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Generates a Java constants class into the consumer's source tree
 * (SPEC §5.7). The configurator wires the output directory into the main
 * source set via {@code srcDir(taskProvider)} so the generated sources
 * participate in the standard {@code compileJava} pipeline.
 *
 * <p>Output FQN:
 * {@code {groupId}.{modId-with-dashes-as-dots}.generated.{className}}.
 * AL-035: the simple {@code className} is configurable via
 * {@link #getClassName()} (default {@code "Constants"}). Per-loader
 * subprojects under an umbrella default to
 * {@code "{LoaderPascalCase}Constants"} (e.g. {@code "FabricConstants"})
 * so the umbrella's {@code Constants} and each loader's variant don't
 * collide in the shared package.
 *
 * <p>Always-included fields when generation is active:
 * {@code GROUP_ID}, {@code MOD_ID}, {@code VERSION},
 * {@code MINECRAFT_VERSION}, {@code FULL_VERSION},
 * {@code GRADLE_PLUGIN_VERSION}, plus — only when
 * {@link #getIncludeLoaderFields()} is true — {@code LOADER} and
 * {@code LOADER_VERSION}. The umbrella project, which has no loader of
 * its own, omits both loader fields; per-loader subprojects include them
 * as today. User-defined values from {@link #getUserValues()} appear after
 * the always-included block.
 */
public abstract class GenerateConstantsTask extends DefaultTask {

    public GenerateConstantsTask() {
        setGroup("Allay");
        setDescription("Generates Constants.java.");
    }

    @Input public abstract Property<String> getGroupId();
    @Input public abstract Property<String> getModId();
    @Input public abstract Property<String> getModVersion();
    @Input public abstract Property<String> getMinecraftVersion();
    @Input public abstract Property<String> getFullVersion();
    @Input public abstract Property<String> getGradlePluginVersion();
    @Input @Optional public abstract Property<String> getLoader();
    @Input @Optional public abstract Property<String> getLoaderVersion();
    @Input public abstract Property<Boolean> getIncludeLoaderFields();
    @Input public abstract Property<String> getClassName();
    @Input public abstract MapProperty<String, Object> getUserValues();
    @Input public abstract Property<Boolean> getGenerateConstantsClass();

    /**
     * AL-035 naming-clash guard. Set on a per-loader subproject's
     * {@code generateConstants} when the parent project is an Allay
     * umbrella — captures the umbrella's effective {@code className} as a
     * lazy Provider so the check happens at task time, not at config
     * traversal. Absent when the project has no umbrella parent (single-
     * project consumer or top-level umbrella).
     */
    @Input @Optional public abstract Property<String> getUmbrellaClassName();

    /** Project path of the umbrella, used only to make the clash error message actionable. */
    @Input @Optional public abstract Property<String> getUmbrellaProjectPath();

    @OutputDirectory public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void generate() throws IOException {
        Path outDir = getOutputDirectory().get().getAsFile().toPath();
        Files.createDirectories(outDir);

        if (!getGenerateConstantsClass().get()) {
            return;
        }

        String simpleName = getClassName().get();
        if (getUmbrellaClassName().isPresent()) {
            String umbrellaName = getUmbrellaClassName().get();
            if (simpleName.equals(umbrellaName)) {
                String packageName = packageName();
                String umbrellaPath = getUmbrellaProjectPath().getOrElse("<umbrella>");
                throw new GradleException(
                        "Generated Constants class FQN '" + packageName + "." + simpleName
                                + "' collides between this subproject (" + getProject().getPath()
                                + ") and its umbrella parent (" + umbrellaPath
                                + "). Both resolve to className='" + simpleName
                                + "'. Override one via `allay { constants { className.set(\"…\") } }`; the"
                                + " defaults (umbrella: 'Constants'; per-loader: '{Loader}Constants',"
                                + " e.g. 'FabricConstants') never collide.");
            }
        }

        writeConstantsClass(outDir, simpleName);
    }

    private void writeConstantsClass(Path outDir, String simpleName) throws IOException {
        String packageName = packageName();
        Path target = sourceFile(outDir, packageName, simpleName);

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
        appendStringField(src, "GRADLE_PLUGIN_VERSION", getGradlePluginVersion().get());
        if (getIncludeLoaderFields().get()) {
            // AL-035: umbrella mode omits LOADER / LOADER_VERSION — the umbrella
            // is loader-agnostic by construction (no `loader_version` property).
            // Per-loader subprojects still emit both.
            appendStringField(src, "LOADER", getLoader().get());
            appendStringField(src, "LOADER_VERSION", getLoaderVersion().get());
        }

        for (Map.Entry<String, Object> entry : getUserValues().get().entrySet()) {
            appendUserField(src, entry.getKey(), entry.getValue());
        }

        src.append("    private ").append(simpleName).append("() {}\n");
        src.append("}\n");

        Files.writeString(target, src.toString());
    }

    private String packageName() {
        // SPEC §5.7: {groupId}.{modId-with-dashes-as-dots}.generated
        return getGroupId().get() + "." + getModId().get().replace('-', '.') + ".generated";
    }

    private static Path sourceFile(Path outDir, String packageName, String simpleName) throws IOException {
        Path target = outDir.resolve(Util.namespaceToPath(packageName)).resolve(simpleName + ".java");
        Files.createDirectories(target.getParent());
        return target;
    }

    private static void appendStringField(StringBuilder src, String name, String value) {
        src.append("    @NotNull\n");
        src.append("    public static final String ").append(name)
                .append(" = ").append(quote(value)).append(";\n\n");
    }

    private static void appendUserField(StringBuilder src, String name, Object value) {
        if (value instanceof String s) {
            appendStringField(src, name, s);
            return;
        }
        src.append("    public static final ").append(javaTypeOf(value)).append(" ").append(name)
                .append(" = ").append(literalOf(value)).append(";\n\n");
    }

    private static String javaTypeOf(Object value) {
        if (value instanceof Integer) return "int";
        if (value instanceof Long) return "long";
        if (value instanceof Float) return "float";
        if (value instanceof Double) return "double";
        if (value instanceof Boolean) return "boolean";
        if (value instanceof Byte) return "byte";
        if (value instanceof Short) return "short";
        if (value instanceof Character) return "char";
        throw new IllegalArgumentException(
                "Unsupported constant value type: " + value.getClass().getName());
    }

    private static String literalOf(Object value) {
        if (value instanceof Long) return value + "L";
        if (value instanceof Float f) return formatFloat(f);
        if (value instanceof Double d) return formatDouble(d);
        if (value instanceof Character c) return "'" + escapeChar(c) + "'";
        if (value instanceof Byte b) return "(byte) " + b;
        if (value instanceof Short s) return "(short) " + s;
        return value.toString();
    }

    private static String formatFloat(Float f) {
        if (f.isNaN()) return "Float.NaN";
        if (f == Float.POSITIVE_INFINITY) return "Float.POSITIVE_INFINITY";
        if (f == Float.NEGATIVE_INFINITY) return "Float.NEGATIVE_INFINITY";
        return f + "f";
    }

    private static String formatDouble(Double d) {
        if (d.isNaN()) return "Double.NaN";
        if (d == Double.POSITIVE_INFINITY) return "Double.POSITIVE_INFINITY";
        if (d == Double.NEGATIVE_INFINITY) return "Double.NEGATIVE_INFINITY";
        return d + "d";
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

    private static String escapeChar(char c) {
        return switch (c) {
            case '\\' -> "\\\\";
            case '\'' -> "\\'";
            case '\n' -> "\\n";
            case '\r' -> "\\r";
            case '\t' -> "\\t";
            default -> String.valueOf(c);
        };
    }
}
