package me.roundaround.allay.access;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Strict parser for Fabric's {@code accessWidener v<1|2> named} text
 * format (SPEC §5.17.1). Designed against Fabric Loom's reference
 * implementation (the same format predecessor that the upstream
 * Fabric Loader's runtime AW reader consumes).
 *
 * <h2>Grammar</h2>
 *
 * <pre>
 * file       ::= header line*
 * header     ::= "accessWidener" SP version SP namespace EOL
 * version    ::= "v1" | "v2"
 * namespace  ::= IDENT
 *
 * line       ::= (comment | empty | directive) EOL
 * comment    ::= "#" any-text
 * empty      ::= whitespace*
 * directive  ::= access SP type SP target
 * access     ::= ("transitive-")? ("accessible" | "extendable" | "mutable")
 * type       ::= "class" | "field" | "method"
 * target     ::= class-name (SP member-name SP descriptor)?
 * </pre>
 *
 * Trailing comments after a directive (a {@code #} followed by any text
 * on the same line as the directive) are stripped before tokenization.
 * Whitespace inside a directive line may be any sequence of spaces or
 * tabs; tokens are split on runs of whitespace.
 *
 * <h2>Strictness</h2>
 *
 * Each parse error throws {@link IllegalArgumentException} with the
 * 1-based line number and the offending content prefixed for build-log
 * actionability. Specifics enforced:
 *
 * <ul>
 *   <li>Header must be the first non-empty / non-comment line and must
 *       use the {@code named} namespace (SPEC §1.2 — no remap step, so
 *       any other namespace would imply a translation Allay does not
 *       perform).</li>
 *   <li>{@code transitive-} prefix is rejected on v1 (it was added in
 *       v2 alongside {@link AccessWidener.Access#MUTABLE}).</li>
 *   <li>{@code mutable} directive is rejected on v1 for the same
 *       reason.</li>
 *   <li>{@code extendable field …} and {@code mutable class/method …}
 *       are caught at the model-construction layer via
 *       {@link AccessWidener.Entry}'s validation rules; the parser
 *       surfaces those failures with the line number prepended.</li>
 *   <li>Unknown directives, malformed token counts, and missing
 *       namespace fail loudly.</li>
 * </ul>
 */
public final class AccessWidenerParser {

    private AccessWidenerParser() {
    }

    /** Parse from a reader. Closes nothing — the caller owns the reader. */
    public static AccessWidener parse(Reader reader) throws IOException {
        Objects.requireNonNull(reader, "reader");
        try (BufferedReader buffered = new BufferedReader(reader)) {
            return parseInternal(buffered);
        }
    }

    /** Convenience: parse from a string. */
    public static AccessWidener parse(String content) {
        try (StringReader reader = new StringReader(content)) {
            return parse(reader);
        } catch (IOException e) {
            // StringReader doesn't throw IOException on read — the wrapper
            // signature requires the catch.
            throw new IllegalStateException("StringReader threw IOException", e);
        }
    }

    private static AccessWidener parseInternal(BufferedReader reader) throws IOException {
        int lineNumber = 0;
        Integer version = null;
        String namespace = null;
        List<AccessWidener.Entry> entries = new ArrayList<>();
        String line;
        while ((line = reader.readLine()) != null) {
            lineNumber++;
            String stripped = stripCommentAndTrim(line);
            if (stripped.isEmpty()) {
                continue;
            }
            if (version == null) {
                // First non-empty content line — must be the header.
                Header header = parseHeader(stripped, lineNumber);
                version = header.version;
                namespace = header.namespace;
                continue;
            }
            entries.add(parseDirective(stripped, lineNumber, version));
        }
        if (version == null) {
            throw new IllegalArgumentException(
                    "AccessWidener file is empty or has no header line. "
                            + "Expected `accessWidener v<1|2> named` on the first non-empty line.");
        }
        return new AccessWidener(version, namespace, entries);
    }

    /**
     * Strip {@code #} trailing comments and surrounding whitespace from
     * a raw line. A {@code #} anywhere on the line starts the comment
     * (matching Fabric Loom's reader); content before the {@code #} is
     * the directive payload.
     */
    private static String stripCommentAndTrim(String line) {
        int hash = line.indexOf('#');
        String body = hash < 0 ? line : line.substring(0, hash);
        return body.trim();
    }

    private record Header(int version, String namespace) {
    }

    private static Header parseHeader(String line, int lineNumber) {
        String[] tokens = line.split("\\s+");
        if (tokens.length != 3 || !"accessWidener".equals(tokens[0])) {
            throw new IllegalArgumentException("Line " + lineNumber
                    + ": expected `accessWidener v<1|2> named` header but got: " + line);
        }
        int parsedVersion;
        try {
            parsedVersion = parseVersionToken(tokens[1]);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Line " + lineNumber
                    + ": " + e.getMessage(), e);
        }
        String namespace = tokens[2];
        if (!"named".equals(namespace)) {
            throw new IllegalArgumentException("Line " + lineNumber
                    + ": Allay only accepts the `named` namespace (SPEC §1.2 — no remap step). "
                    + "Got `" + namespace + "`.");
        }
        return new Header(parsedVersion, namespace);
    }

    private static int parseVersionToken(String token) {
        if (token.length() != 2 || token.charAt(0) != 'v') {
            throw new IllegalArgumentException(
                    "Version token must look like `v<1|2>` (expected header: "
                            + "`accessWidener v<1|2> named`). Got `" + token + "`.");
        }
        char digit = token.charAt(1);
        if (digit != '1' && digit != '2') {
            throw new IllegalArgumentException(
                    "Only `v1` and `v2` AccessWidener versions are supported. Got `" + token + "`.");
        }
        return digit - '0';
    }

    private static AccessWidener.Entry parseDirective(String line, int lineNumber, int version) {
        String[] tokens = line.split("\\s+");
        if (tokens.length < 3) {
            throw new IllegalArgumentException("Line " + lineNumber
                    + ": directive needs at least <access> <type> <target>. Got: " + line);
        }
        AccessSpec accessSpec = parseAccessToken(tokens[0], lineNumber, version);
        String type = tokens[1];
        try {
            return switch (type) {
                case "class" -> parseClassDirective(accessSpec, tokens, lineNumber);
                case "field" -> parseFieldDirective(accessSpec, tokens, lineNumber, version);
                case "method" -> parseMethodDirective(accessSpec, tokens, lineNumber);
                default -> throw new IllegalArgumentException(
                        "unknown target kind `" + type + "` (expected class/field/method).");
            };
        } catch (IllegalArgumentException e) {
            // Combination errors from Entry's validator land here without
            // a line prefix — wrap to add one.
            if (e.getMessage() != null && e.getMessage().startsWith("Line ")) {
                throw e;
            }
            throw new IllegalArgumentException("Line " + lineNumber + ": " + e.getMessage(), e);
        }
    }

    private record AccessSpec(AccessWidener.Access access, boolean transitive) {
    }

    private static AccessSpec parseAccessToken(String token, int lineNumber, int version) {
        boolean transitive = false;
        String remainder = token;
        if (token.startsWith("transitive-")) {
            if (version == 1) {
                throw new IllegalArgumentException("Line " + lineNumber
                        + ": `transitive-` prefix is v2-only; this file is v1.");
            }
            transitive = true;
            remainder = token.substring("transitive-".length());
        }
        AccessWidener.Access access = switch (remainder) {
            case "accessible" -> AccessWidener.Access.ACCESSIBLE;
            case "extendable" -> AccessWidener.Access.EXTENDABLE;
            case "mutable" -> {
                if (version == 1) {
                    throw new IllegalArgumentException("Line " + lineNumber
                            + ": `mutable` is v2-only; this file is v1.");
                }
                yield AccessWidener.Access.MUTABLE;
            }
            default -> throw new IllegalArgumentException("Line " + lineNumber
                    + ": unknown directive `" + token + "` "
                    + "(expected accessible / extendable / mutable, optionally prefixed `transitive-`).");
        };
        return new AccessSpec(access, transitive);
    }

    private static AccessWidener.Entry parseClassDirective(
            AccessSpec spec, String[] tokens, int lineNumber) {
        if (tokens.length != 3) {
            throw new IllegalArgumentException(
                    "class directive expects exactly 3 tokens `<access> class <internal-name>`. "
                            + "Got " + tokens.length + ".");
        }
        return new AccessWidener.Entry(spec.access, spec.transitive,
                new AccessWidener.ClassTarget(tokens[2]));
    }

    private static AccessWidener.Entry parseFieldDirective(
            AccessSpec spec, String[] tokens, int lineNumber, int version) {
        if (tokens.length != 5) {
            throw new IllegalArgumentException(
                    "field directive expects 5 tokens `<access> field <owner> <name> <descriptor>`. "
                            + "Got " + tokens.length + ".");
        }
        return new AccessWidener.Entry(spec.access, spec.transitive,
                new AccessWidener.FieldTarget(tokens[2], tokens[3], tokens[4]));
    }

    private static AccessWidener.Entry parseMethodDirective(
            AccessSpec spec, String[] tokens, int lineNumber) {
        if (tokens.length != 5) {
            throw new IllegalArgumentException(
                    "method directive expects 5 tokens `<access> method <owner> <name> <descriptor>`. "
                            + "Got " + tokens.length + ".");
        }
        return new AccessWidener.Entry(spec.access, spec.transitive,
                new AccessWidener.MethodTarget(tokens[2], tokens[3], tokens[4]));
    }
}
