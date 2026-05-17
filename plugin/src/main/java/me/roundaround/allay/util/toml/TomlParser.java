package me.roundaround.allay.util.toml;

import java.util.ArrayList;
import java.util.List;

/**
 * Minimal TOML parser covering the subset of the format that appears
 * in Minecraft mod manifests ({@code neoforge.mods.toml} /
 * {@code mods.toml}):
 *
 * <ul>
 *   <li>Top-level {@code key = value} pairs (bare or quoted keys, dotted keys).</li>
 *   <li>Standard tables ({@code [a.b.c]}) and array-of-tables ({@code [[a.b.c]]}).</li>
 *   <li>Basic strings ({@code "..."}), literal strings ({@code '...'}),
 *       multiline basic ({@code """..."""}), multiline literal ({@code '''...'''}).</li>
 *   <li>Integers, booleans.</li>
 *   <li>Inline arrays of scalars ({@code key = [a, b, c]}, may span lines).</li>
 *   <li>Comments ({@code # ...}) — skipped, not preserved.</li>
 * </ul>
 *
 * <p>Out-of-scope (intentional): TOML date / time / float types, inline
 * tables, hex / octal / binary integers, underscored digit groups. None of
 * these appear in the manifests Allay produces or consumes. Inputs that use
 * them will fail with a {@link TomlException} flagging the unsupported
 * construct so a future addition is bounded to this one class.
 *
 * <p>This parser does NOT preserve comments or original indentation —
 * those are dropped during the parse pass. The writer side
 * ({@link TomlWriter}) emits canonical formatting that preserves only
 * insertion order, which is the property AL-029 was opened against
 * (the predecessor's {@code night-config} re-ordered keys on write).
 */
final class TomlParser {

    private final String input;
    private int pos;
    private int line = 1;
    private int col = 1;

    private final TomlTable root = new TomlTable();
    /** The table key=value lines currently land in (root, or the most recent header's contents). */
    private TomlTable currentTable = root;

    private TomlParser(String input) {
        this.input = input == null ? "" : input;
    }

    static TomlTable parse(String source) {
        TomlParser p = new TomlParser(source);
        p.parseDocument();
        return p.root;
    }

    private void parseDocument() {
        while (pos < input.length()) {
            skipWhitespaceAndCommentLines();
            if (pos >= input.length()) {
                return;
            }
            char c = current();
            if (c == '[') {
                parseTableHeader();
            } else {
                parseKeyValueLine();
            }
        }
    }

    // ---- top-level constructs ----

    private void parseTableHeader() {
        expect('[');
        boolean isAot = false;
        if (pos < input.length() && current() == '[') {
            advance();
            isAot = true;
        }
        skipInlineWhitespace();
        List<String> path = parseKeyPath();
        skipInlineWhitespace();
        if (isAot) {
            expect(']');
            expect(']');
        } else {
            expect(']');
        }
        skipInlineWhitespace();
        // Trailing comment / EOL
        if (pos < input.length() && current() == '#') {
            skipToEndOfLine();
        }
        consumeNewlineOrEof();
        if (isAot) {
            currentTable = appendArrayOfTablesEntry(path);
        } else {
            currentTable = createStandardTable(path);
        }
    }

    private TomlTable appendArrayOfTablesEntry(List<String> path) {
        TomlTable parent = walkOrCreateTables(path.subList(0, path.size() - 1));
        String leaf = path.get(path.size() - 1);
        List<TomlTable> list = parent.ensureArrayOfTables(leaf);
        TomlTable entry = new TomlTable();
        list.add(entry);
        return entry;
    }

    private TomlTable createStandardTable(List<String> path) {
        TomlTable parent = walkOrCreateTables(path.subList(0, path.size() - 1));
        String leaf = path.get(path.size() - 1);
        Object existing = parent.get(leaf);
        if (existing instanceof TomlTable t) {
            return t;
        }
        TomlTable created = new TomlTable();
        parent.set(leaf, created);
        return created;
    }

    private TomlTable walkOrCreateTables(List<String> path) {
        TomlTable cursor = root;
        for (String segment : path) {
            Object existing = cursor.get(segment);
            if (existing instanceof TomlTable t) {
                cursor = t;
            } else {
                TomlTable created = new TomlTable();
                cursor.set(segment, created);
                cursor = created;
            }
        }
        return cursor;
    }

    private void parseKeyValueLine() {
        List<String> keyPath = parseKeyPath();
        skipInlineWhitespace();
        expect('=');
        skipInlineWhitespace();
        Object value = parseValue();
        skipInlineWhitespace();
        if (pos < input.length() && current() == '#') {
            skipToEndOfLine();
        }
        consumeNewlineOrEof();
        if (keyPath.size() == 1) {
            currentTable.set(keyPath.get(0), value);
        } else {
            currentTable.set(keyPath, value);
        }
    }

    // ---- keys ----

    private List<String> parseKeyPath() {
        List<String> path = new ArrayList<>();
        path.add(parseKeySegment());
        skipInlineWhitespace();
        while (pos < input.length() && current() == '.') {
            advance();
            skipInlineWhitespace();
            path.add(parseKeySegment());
            skipInlineWhitespace();
        }
        return path;
    }

    private String parseKeySegment() {
        if (pos >= input.length()) {
            throw error("expected key segment");
        }
        char c = current();
        if (c == '"') {
            return parseBasicString();
        }
        if (c == '\'') {
            return parseLiteralString();
        }
        // Bare key: A-Za-z0-9_-
        int start = pos;
        while (pos < input.length()) {
            char ch = current();
            if ((ch >= 'A' && ch <= 'Z')
                    || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9')
                    || ch == '_' || ch == '-') {
                advance();
            } else {
                break;
            }
        }
        if (pos == start) {
            throw error("expected bare key character");
        }
        return input.substring(start, pos);
    }

    // ---- values ----

    private Object parseValue() {
        if (pos >= input.length()) {
            throw error("expected value");
        }
        char c = current();
        if (c == '"') {
            if (startsWith("\"\"\"")) {
                return parseMultilineBasicString();
            }
            return parseBasicString();
        }
        if (c == '\'') {
            if (startsWith("'''")) {
                return parseMultilineLiteralString();
            }
            return parseLiteralString();
        }
        if (c == '[') {
            return parseInlineArray();
        }
        if (c == 't' || c == 'f') {
            return parseBoolean();
        }
        if (c == '-' || c == '+' || (c >= '0' && c <= '9')) {
            return parseInteger();
        }
        if (c == '{') {
            throw error("inline tables are not supported");
        }
        throw error("unexpected character '" + c + "' at start of value");
    }

    private String parseBasicString() {
        expect('"');
        StringBuilder sb = new StringBuilder();
        while (pos < input.length()) {
            char c = current();
            if (c == '"') {
                advance();
                return sb.toString();
            }
            if (c == '\n' || c == '\r') {
                throw error("unterminated basic string (newline inside \"\")");
            }
            if (c == '\\') {
                advance();
                sb.append(consumeEscape(false));
            } else {
                sb.append(c);
                advance();
            }
        }
        throw error("unterminated basic string");
    }

    private String parseLiteralString() {
        expect('\'');
        int start = pos;
        while (pos < input.length() && current() != '\'') {
            char c = current();
            if (c == '\n' || c == '\r') {
                throw error("unterminated literal string (newline inside '')");
            }
            advance();
        }
        if (pos >= input.length()) {
            throw error("unterminated literal string");
        }
        String s = input.substring(start, pos);
        advance(); // consume closing '
        return s;
    }

    private String parseMultilineBasicString() {
        expect('"'); expect('"'); expect('"');
        // TOML quirk: a newline immediately after the opening delimiter is trimmed.
        if (pos < input.length() && current() == '\r') advance();
        if (pos < input.length() && current() == '\n') advance();
        StringBuilder sb = new StringBuilder();
        while (pos < input.length()) {
            if (startsWith("\"\"\"")) {
                pos += 3; col += 3;
                // TOML allows up to two extra " before the terminator.
                int extras = 0;
                while (extras < 2 && pos < input.length() && current() == '"') {
                    sb.append('"');
                    advance();
                    extras++;
                }
                return sb.toString();
            }
            char c = current();
            if (c == '\\') {
                advance();
                if (pos < input.length() && (current() == '\n' || current() == '\r' || isInlineWhitespace(current()))) {
                    // line-ending backslash: consume whitespace + newlines until next non-whitespace
                    while (pos < input.length() && (current() == '\n' || current() == '\r' || isInlineWhitespace(current()))) {
                        advance();
                    }
                } else {
                    sb.append(consumeEscape(true));
                }
            } else {
                sb.append(c);
                advance();
            }
        }
        throw error("unterminated multiline basic string");
    }

    private String parseMultilineLiteralString() {
        expect('\''); expect('\''); expect('\'');
        if (pos < input.length() && current() == '\r') advance();
        if (pos < input.length() && current() == '\n') advance();
        StringBuilder sb = new StringBuilder();
        while (pos < input.length()) {
            if (startsWith("'''")) {
                pos += 3; col += 3;
                int extras = 0;
                while (extras < 2 && pos < input.length() && current() == '\'') {
                    sb.append('\'');
                    advance();
                    extras++;
                }
                return sb.toString();
            }
            sb.append(current());
            advance();
        }
        throw error("unterminated multiline literal string");
    }

    private char consumeEscape(boolean multiline) {
        if (pos >= input.length()) {
            throw error("dangling backslash escape");
        }
        char c = current();
        advance();
        return switch (c) {
            case 'b' -> '\b';
            case 't' -> '\t';
            case 'n' -> '\n';
            case 'f' -> '\f';
            case 'r' -> '\r';
            case '"' -> '"';
            case '\\' -> '\\';
            case '/' -> '/';
            case 'u' -> consumeUnicodeEscape(4);
            case 'U' -> consumeUnicodeEscape(8);
            default -> throw error("unknown escape sequence \\" + c
                    + (multiline ? " in multiline string" : ""));
        };
    }

    private char consumeUnicodeEscape(int digits) {
        if (pos + digits > input.length()) {
            throw error("truncated unicode escape");
        }
        int codepoint = 0;
        for (int i = 0; i < digits; i++) {
            char c = current();
            int v;
            if (c >= '0' && c <= '9') v = c - '0';
            else if (c >= 'a' && c <= 'f') v = c - 'a' + 10;
            else if (c >= 'A' && c <= 'F') v = c - 'A' + 10;
            else throw error("invalid hex digit in unicode escape");
            codepoint = (codepoint << 4) | v;
            advance();
        }
        if (codepoint > 0xFFFF) {
            // Surrogate pair only matters for non-BMP. The parser returns a single
            // char per consumeEscape; if needed for non-BMP, callers should extend.
            throw error("unicode escape outside BMP not supported");
        }
        return (char) codepoint;
    }

    private Boolean parseBoolean() {
        if (startsWith("true")) {
            pos += 4; col += 4;
            return Boolean.TRUE;
        }
        if (startsWith("false")) {
            pos += 5; col += 5;
            return Boolean.FALSE;
        }
        throw error("expected boolean");
    }

    private Long parseInteger() {
        int start = pos;
        if (current() == '+' || current() == '-') {
            advance();
        }
        if (pos >= input.length() || !(current() >= '0' && current() <= '9')) {
            throw error("expected digit after sign");
        }
        while (pos < input.length() && current() >= '0' && current() <= '9') {
            advance();
        }
        // Reject decimals / scientific notation / dates — explicitly out of scope.
        if (pos < input.length()) {
            char next = current();
            if (next == '.' || next == 'e' || next == 'E' || next == 'T' || next == '-' || next == ':') {
                throw error("non-integer numeric values are not supported (saw '" + next + "')");
            }
        }
        return Long.parseLong(input.substring(start, pos));
    }

    private List<Object> parseInlineArray() {
        expect('[');
        List<Object> items = new ArrayList<>();
        skipWhitespaceAndCommentsAcrossLines();
        if (pos < input.length() && current() == ']') {
            advance();
            return items;
        }
        while (true) {
            skipWhitespaceAndCommentsAcrossLines();
            Object value = parseValue();
            items.add(value);
            skipWhitespaceAndCommentsAcrossLines();
            if (pos >= input.length()) {
                throw error("unterminated inline array");
            }
            if (current() == ',') {
                advance();
                skipWhitespaceAndCommentsAcrossLines();
                if (pos < input.length() && current() == ']') {
                    advance();
                    return items;
                }
                continue;
            }
            if (current() == ']') {
                advance();
                return items;
            }
            throw error("expected ',' or ']' in inline array");
        }
    }

    // ---- helpers ----

    private void skipWhitespaceAndCommentLines() {
        while (pos < input.length()) {
            char c = current();
            if (isInlineWhitespace(c)) {
                advance();
            } else if (c == '\n' || c == '\r') {
                advance();
            } else if (c == '#') {
                skipToEndOfLine();
                // Don't consume the EOL here — the next loop iteration handles it.
            } else {
                return;
            }
        }
    }

    private void skipWhitespaceAndCommentsAcrossLines() {
        while (pos < input.length()) {
            char c = current();
            if (isInlineWhitespace(c) || c == '\n' || c == '\r') {
                advance();
            } else if (c == '#') {
                skipToEndOfLine();
            } else {
                return;
            }
        }
    }

    private void skipInlineWhitespace() {
        while (pos < input.length() && isInlineWhitespace(current())) {
            advance();
        }
    }

    private void skipToEndOfLine() {
        while (pos < input.length() && current() != '\n' && current() != '\r') {
            advance();
        }
    }

    private void consumeNewlineOrEof() {
        if (pos >= input.length()) {
            return;
        }
        char c = current();
        if (c == '\r') {
            advance();
            if (pos < input.length() && current() == '\n') {
                advance();
            }
            return;
        }
        if (c == '\n') {
            advance();
            return;
        }
        throw error("expected end of line, got '" + c + "'");
    }

    private static boolean isInlineWhitespace(char c) {
        return c == ' ' || c == '\t';
    }

    private char current() {
        return input.charAt(pos);
    }

    private char peek() {
        return pos + 1 < input.length() ? input.charAt(pos + 1) : '\0';
    }

    private boolean startsWith(String s) {
        return input.regionMatches(pos, s, 0, s.length());
    }

    private void advance() {
        char c = input.charAt(pos);
        pos++;
        if (c == '\n') {
            line++;
            col = 1;
        } else {
            col++;
        }
    }

    private void expect(char expected) {
        if (pos >= input.length() || current() != expected) {
            throw error("expected '" + expected + "'");
        }
        advance();
    }

    private TomlException error(String message) {
        return new TomlException(message, line, col);
    }
}
