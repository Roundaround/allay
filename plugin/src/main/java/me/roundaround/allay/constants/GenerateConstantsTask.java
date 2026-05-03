package me.roundaround.allay.constants;

import me.roundaround.allay.util.Util;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/**
 * Generates {@code Constants.java} (and {@code Variant.java} when variants
 * are configured) into the consumer's source tree (SPEC §5.7). The
 * configurator wires the output directory into the main source set via
 * {@code srcDir(taskProvider)} so the generated sources participate in
 * the standard {@code compileJava} pipeline.
 *
 * <p>Output FQNs:
 * <ul>
 *   <li>{@code {groupId}.{modId-with-dashes-as-dots}.generated.Constants}</li>
 *   <li>{@code {groupId}.{modId-with-dashes-as-dots}.generated.Variant}
 *       (when {@link #getGenerateVariantEnum()} is true)</li>
 * </ul>
 *
 * <p>Always-included Constants fields: {@code GROUP_ID}, {@code MOD_ID},
 * {@code VERSION}, {@code MINECRAFT_VERSION}, {@code FULL_VERSION},
 * {@code GRADLE_PLUGIN_VERSION}, plus {@code ACTIVE_VARIANT} of type
 * {@code Variant} when the Variant enum is being generated. User-defined
 * values from {@link #getUserValues()} appear after.
 */
public abstract class GenerateConstantsTask extends DefaultTask {

    public GenerateConstantsTask() {
        setGroup("Allay");
        setDescription("Generates Constants.java and (when variants present) Variant.java.");
    }

    @Input public abstract Property<String> getGroupId();
    @Input public abstract Property<String> getModId();
    @Input public abstract Property<String> getModVersion();
    @Input public abstract Property<String> getMinecraftVersion();
    @Input public abstract Property<String> getFullVersion();
    @Input public abstract Property<String> getGradlePluginVersion();
    @Input public abstract Property<String> getActiveVariant();
    @Input public abstract MapProperty<String, Object> getUserValues();
    @Input public abstract SetProperty<String> getVariantNames();
    @Input public abstract Property<Boolean> getGenerateConstantsClass();
    @Input public abstract Property<Boolean> getGenerateVariantEnum();
    @OutputDirectory public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void generate() throws IOException {
        Path outDir = getOutputDirectory().get().getAsFile().toPath();
        Files.createDirectories(outDir);

        if (getGenerateConstantsClass().get()) {
            writeConstantsClass(outDir);
        }
        if (getGenerateVariantEnum().get()) {
            writeVariantEnum(outDir);
        }
    }

    private void writeConstantsClass(Path outDir) throws IOException {
        String packageName = packageName();
        Path target = sourceFile(outDir, packageName, "Constants");

        StringBuilder src = new StringBuilder();
        src.append("package ").append(packageName).append(";\n\n");
        src.append("import org.jetbrains.annotations.NotNull;\n\n");
        src.append("@SuppressWarnings(\"unused\")\n");
        src.append("public final class Constants {\n");

        appendStringField(src, "GROUP_ID", getGroupId().get());
        appendStringField(src, "MOD_ID", getModId().get());
        appendStringField(src, "VERSION", getModVersion().get());
        appendStringField(src, "MINECRAFT_VERSION", getMinecraftVersion().get());
        appendStringField(src, "FULL_VERSION", getFullVersion().get());
        appendStringField(src, "GRADLE_PLUGIN_VERSION", getGradlePluginVersion().get());

        for (Map.Entry<String, Object> entry : getUserValues().get().entrySet()) {
            appendUserField(src, entry.getKey(), entry.getValue());
        }

        if (getGenerateVariantEnum().get()) {
            String activeName = activeVariantConstantName();
            src.append("    @NotNull\n");
            src.append("    public static final Variant ACTIVE_VARIANT = Variant.").append(activeName).append(";\n\n");
        }

        src.append("    private Constants() {}\n");
        src.append("}\n");

        Files.writeString(target, src.toString());
    }

    private void writeVariantEnum(Path outDir) throws IOException {
        String packageName = packageName();
        Path target = sourceFile(outDir, packageName, "Variant");

        Set<String> variantNames = getVariantNames().get();

        StringBuilder src = new StringBuilder();
        src.append("package ").append(packageName).append(";\n\n");
        src.append("@SuppressWarnings(\"unused\")\n");
        src.append("public enum Variant {\n");

        // BASE always emitted first with empty id.
        src.append("    BASE(\"\")");
        for (String name : variantNames) {
            String constant = Util.toUpperSnakeCase(name);
            String id = Util.toUpperSnakeCase(name);
            src.append(",\n    ").append(constant).append("(\"").append(id).append("\")");
        }
        src.append(";\n\n");

        src.append("    private final String id;\n\n");
        src.append("    Variant(String id) {\n");
        src.append("        this.id = id;\n");
        src.append("    }\n\n");
        src.append("    @Override\n");
        src.append("    public String toString() {\n");
        src.append("        return this.id;\n");
        src.append("    }\n");
        src.append("}\n");

        Files.writeString(target, src.toString());
    }

    private String packageName() {
        // SPEC §5.7: {groupId}.{modId-with-dashes-as-dots}.generated
        return getGroupId().get() + "." + getModId().get().replace('-', '.') + ".generated";
    }

    private String activeVariantConstantName() {
        String active = getActiveVariant().getOrElse("");
        if (active.isBlank() || "BASE".equals(active)) {
            return "BASE";
        }
        return Util.toUpperSnakeCase(active);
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
