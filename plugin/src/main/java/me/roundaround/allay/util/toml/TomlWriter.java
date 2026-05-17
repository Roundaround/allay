package me.roundaround.allay.util.toml;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Canonical TOML writer. Walks the {@link TomlTable} tree in insertion
 * order, emitting:
 *
 * <ul>
 *   <li>Scalar entries first at each level ({@code key = value} lines).</li>
 *   <li>Then nested standard tables ({@code [a.b]} headers + their entries,
 *       recursing).</li>
 *   <li>Then nested array-of-tables ({@code [[a.b]]} headers, once per
 *       entry, with each entry's contents written under it).</li>
 * </ul>
 *
 * <p>Order between scalars and sub-tables at a given level is not
 * preserved as authored — TOML's grammar requires all key=value pairs
 * for a section to appear before any sub-section header anyway, so the
 * canonical "scalars first, then sub-sections" emission matches what
 * any other TOML writer produces. Within each category, insertion
 * order is preserved.
 *
 * <p>String encoding chooses the cheapest form per value:
 * <ul>
 *   <li>Single-line basic ({@code "..."}) for strings without unsupported
 *       characters that fit on one line — covers all manifest values.</li>
 *   <li>Multiline basic ({@code """..."""}) when the value contains
 *       newlines.</li>
 * </ul>
 */
final class TomlWriter {

    private final StringBuilder out = new StringBuilder();

    private TomlWriter() {}

    static String write(TomlTable root) {
        TomlWriter w = new TomlWriter();
        w.writeTable(root, List.of());
        return w.out.toString();
    }

    private void writeTable(TomlTable table, List<String> prefix) {
        // Pass 1: scalar entries (and inline arrays).
        boolean wroteAny = false;
        for (Map.Entry<String, Object> entry : table.entries().entrySet()) {
            Object value = entry.getValue();
            if (isStandardTable(value) || isArrayOfTables(value)) {
                continue;
            }
            out.append(formatKey(entry.getKey()))
                    .append(" = ")
                    .append(formatValue(value))
                    .append('\n');
            wroteAny = true;
        }

        // Pass 2: standard nested tables.
        // Skip the empty-header case (the table has no scalars and only
        // contains further tables / AOT) — emitting [parent] when all of
        // its content has its own [parent.child] / [[parent.child]]
        // headers produces a redundant blank section. The recursion still
        // visits children to emit their headers.
        for (Map.Entry<String, Object> entry : table.entries().entrySet()) {
            if (!(entry.getValue() instanceof TomlTable nested)) {
                continue;
            }
            List<String> path = new ArrayList<>(prefix);
            path.add(entry.getKey());
            if (hasAnyScalar(nested)) {
                if (wroteAny || !prefix.isEmpty()) {
                    out.append('\n');
                }
                out.append('[').append(formatKeyPath(path)).append("]\n");
                wroteAny = true;
            }
            writeTable(nested, path);
        }

        // Pass 3: array-of-tables.
        for (Map.Entry<String, Object> entry : table.entries().entrySet()) {
            if (!isArrayOfTables(entry.getValue())) {
                continue;
            }
            List<String> path = new ArrayList<>(prefix);
            path.add(entry.getKey());
            @SuppressWarnings("unchecked")
            List<TomlTable> entries = (List<TomlTable>) entry.getValue();
            for (TomlTable child : entries) {
                if (wroteAny || !prefix.isEmpty()) {
                    out.append('\n');
                }
                out.append("[[").append(formatKeyPath(path)).append("]]\n");
                writeTable(child, path);
                wroteAny = true;
            }
        }
    }

    private static boolean isStandardTable(Object value) {
        return value instanceof TomlTable;
    }

    /**
     * True when {@code table} carries at least one entry that would be
     * emitted as a scalar {@code key = value} line at its own level
     * (rather than recursively as a sub-section). Used by the writer
     * to skip empty {@code [parent]} headers whose only content is
     * further nested tables or AOT entries.
     */
    private static boolean hasAnyScalar(TomlTable table) {
        for (Object value : table.entries().values()) {
            if (!isStandardTable(value) && !isArrayOfTables(value)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isArrayOfTables(Object value) {
        if (!(value instanceof List<?> list) || list.isEmpty()) {
            return false;
        }
        for (Object item : list) {
            if (!(item instanceof TomlTable)) {
                return false;
            }
        }
        return true;
    }

    /** Pattern of characters allowed in a bare key (TOML spec: A-Z a-z 0-9 _ -). */
    private static final Pattern BARE_KEY = Pattern.compile("[A-Za-z0-9_-]+");

    private static String formatKey(String key) {
        if (BARE_KEY.matcher(key).matches()) {
            return key;
        }
        return formatBasicString(key);
    }

    private static String formatKeyPath(List<String> path) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < path.size(); i++) {
            if (i > 0) sb.append('.');
            sb.append(formatKey(path.get(i)));
        }
        return sb.toString();
    }

    private static String formatValue(Object value) {
        if (value == null) {
            throw new TomlException("cannot serialize null value");
        }
        if (value instanceof String s) {
            return formatString(s);
        }
        if (value instanceof Boolean b) {
            return b ? "true" : "false";
        }
        if (value instanceof Long l) {
            return Long.toString(l);
        }
        if (value instanceof Integer i) {
            return Integer.toString(i);
        }
        if (value instanceof List<?> list) {
            return formatInlineArray(list);
        }
        if (value instanceof TomlTable) {
            // Tables are handled by writeTable, not formatValue — getting here
            // means a TomlTable was used as a scalar value, which should be
            // emitted as a header instead. The caller's structure is wrong.
            throw new TomlException("cannot serialize TomlTable as inline value (use a section header)");
        }
        throw new TomlException("unsupported value type: " + value.getClass().getName());
    }

    private static String formatString(String s) {
        if (s.indexOf('\n') >= 0) {
            return formatMultilineBasicString(s);
        }
        return formatBasicString(s);
    }

    private static String formatBasicString(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04X", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static String formatMultilineBasicString(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 10);
        sb.append("\"\"\"\n");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\t' -> sb.append("\\t");
                case '\n' -> sb.append('\n');
                case '\r' -> {} // strip lone \r — let \n carry the newline
                default -> {
                    if (c == '"' && i + 2 < s.length() && s.charAt(i + 1) == '"' && s.charAt(i + 2) == '"') {
                        sb.append("\\\"");
                    } else if (c < 0x20) {
                        sb.append(String.format("\\u%04X", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append("\"\"\"");
        return sb.toString();
    }

    private static String formatInlineArray(List<?> list) {
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        boolean first = true;
        for (Object item : list) {
            if (!first) sb.append(", ");
            sb.append(formatValue(item));
            first = false;
        }
        sb.append(']');
        return sb.toString();
    }
}
