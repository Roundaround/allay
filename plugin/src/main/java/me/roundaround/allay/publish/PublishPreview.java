package me.roundaround.allay.publish;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Renders a publish task's resolved metadata as an aligned, boxed
 * key→value block for {@code --preview} (dry-run) output. Pure formatting.
 */
public final class PublishPreview {

    private PublishPreview() {
    }

    /** One labelled field. {@code value} may contain {@code "\n"} for multi-line values. */
    public record Row(String label, String value) {
    }

    /**
     * Box-drawn, column-aligned render of {@code rows} under {@code header}.
     * Continuation lines of a multi-line value are indented under the value
     * column so the layout stays readable.
     */
    public static String render(String header, List<Row> rows) {
        int labelWidth = rows.stream().mapToInt(r -> r.label().length()).max().orElse(0);

        List<String> body = new ArrayList<>();
        for (Row row : rows) {
            String[] lines = row.value().isEmpty() ? new String[]{""} : row.value().split("\n", -1);
            body.add("│ " + pad(row.label(), labelWidth) + "   " + lines[0]);
            String indent = "│ " + " ".repeat(labelWidth) + "   ";
            for (int i = 1; i < lines.length; i++) {
                body.add(indent + lines[i]);
            }
        }

        String top = "┌─ " + header + " ";
        int width = Math.max(top.length(), body.stream().mapToInt(String::length).max().orElse(0));
        top += "─".repeat(Math.max(0, width - top.length()));
        String bottom = "└" + "─".repeat(Math.max(0, width - 1));

        StringBuilder sb = new StringBuilder("\n").append(top).append("\n");
        for (String line : body) {
            sb.append(line).append("\n");
        }
        return sb.append(bottom).toString();
    }

    private static String pad(String s, int width) {
        return s.length() >= width ? s : s + " ".repeat(width - s.length());
    }

    // ---- shared field formatters ----

    /** {@code "name   (label)"} per attachment, newline-separated; {@code "(none)"} if empty. */
    public static String files(ReleaseMetadata metadata) {
        List<String> lines = new ArrayList<>();
        for (ReleaseMetadata.Attachment a : metadata.attachments()) {
            lines.add(a.file().getFileName() + "   (" + a.label() + ")");
        }
        return lines.isEmpty() ? "(none)" : String.join("\n", lines);
    }

    /** Non-empty dependency buckets as {@code "bucket: a, b"}, newline-separated; {@code "(none)"} if all empty. */
    public static String deps(Map<String, List<String>> buckets) {
        List<String> lines = new ArrayList<>();
        for (String bucket : List.of("required", "optional", "incompatible", "embedded")) {
            List<String> ids = buckets.getOrDefault(bucket, List.of());
            if (!ids.isEmpty()) {
                lines.add(bucket + ": " + String.join(", ", ids));
            }
        }
        return lines.isEmpty() ? "(none)" : String.join("\n", lines);
    }

    public static String orNone(String s) {
        return s == null || s.isBlank() ? "(none)" : s;
    }
}
