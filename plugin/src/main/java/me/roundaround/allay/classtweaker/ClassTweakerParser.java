package me.roundaround.allay.classtweaker;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Strict parser for Fabric's {@code classTweaker v1 official} text
 * format (SPEC §5.17.1). Designed against Fabric's
 * <a href="https://docs.fabricmc.net/develop/class-tweakers/">Class
 * Tweakers documentation</a> — the v2 successor to access wideners,
 * with extended directives for interface injection and enum extension.
 *
 * <h2>Grammar</h2>
 *
 * <pre>
 * file       ::= header line*
 * header     ::= "classTweaker" SP version SP namespace EOL
 * version    ::= "v1"
 * namespace  ::= "official"
 *
 * line       ::= (comment | empty | directive) EOL
 * comment    ::= "#" any-text
 * empty      ::= whitespace*
 * directive  ::= access-line | inject-line | enum-line
 *
 * access-line ::= ("transitive-")? ("accessible" | "extendable" | "mutable") SP type SP target
 * type        ::= "class" | "field" | "method"
 * target      ::= class-name (SP member-name SP descriptor)?
 *
 * inject-line ::= ("transitive-")? "inject-interface" SP target-class SP interface-class-with-signature
 * enum-line   ::= ("transitive-")? "extend-enum" SP target-enum SP constant-name
 * </pre>
 *
 * Whitespace separates tokens (any run of spaces / tabs). Comments
 * after a directive (a {@code #} on the same line) are stripped before
 * tokenization.
 *
 * <h2>Strictness</h2>
 *
 * Each parse error throws {@link IllegalArgumentException} with the
 * 1-based line number and the offending content for build-log
 * actionability. Specific rules enforced:
 *
 * <ul>
 *   <li>Header must be the first non-empty / non-comment line and must
 *       use the {@code official} namespace (SPEC §1.2 — no remap step,
 *       so any other namespace would imply a translation Allay does
 *       not perform).</li>
 *   <li>{@code extendable field …} and {@code mutable class/method …}
 *       are caught at the model-construction layer via
 *       {@link ClassTweaker.Entry}'s validation rules; the parser
 *       surfaces those failures with the line number prepended.</li>
 *   <li>Unknown directives, malformed token counts, and missing
 *       namespace fail loudly.</li>
 *   <li>{@code extend-enum} v1 supports only argument-less constants
 *       (no constructor parameters); extra tokens beyond the constant
 *       name are rejected — Fabric's spec may add constructor-arg
 *       support later, at which point this parser extends.</li>
 * </ul>
 */
public final class ClassTweakerParser {

    private ClassTweakerParser() {
    }

    /** Parse from a reader. The caller owns the reader. */
    public static ClassTweaker parse(Reader reader) throws IOException {
        Objects.requireNonNull(reader, "reader");
        try (BufferedReader buffered = new BufferedReader(reader)) {
            return parseInternal(buffered);
        }
    }

    /** Convenience: parse from a string. */
    public static ClassTweaker parse(String content) {
        try (StringReader reader = new StringReader(content)) {
            return parse(reader);
        } catch (IOException e) {
            // StringReader doesn't throw on read; the signature requires the catch.
            throw new IllegalStateException("StringReader threw IOException", e);
        }
    }

    private static ClassTweaker parseInternal(BufferedReader reader) throws IOException {
        int lineNumber = 0;
        Integer version = null;
        String namespace = null;
        List<ClassTweaker.Entry> entries = new ArrayList<>();
        String line;
        while ((line = reader.readLine()) != null) {
            lineNumber++;
            String stripped = stripCommentAndTrim(line);
            if (stripped.isEmpty()) {
                continue;
            }
            if (version == null) {
                Header header = parseHeader(stripped, lineNumber);
                version = header.version;
                namespace = header.namespace;
                continue;
            }
            entries.add(parseDirective(stripped, lineNumber));
        }
        if (version == null) {
            throw new IllegalArgumentException(
                    "ClassTweaker file is empty or has no header line. "
                            + "Expected `classTweaker v1 official` on the first non-empty line.");
        }
        return new ClassTweaker(version, namespace, entries);
    }

    private static String stripCommentAndTrim(String line) {
        int hash = line.indexOf('#');
        String body = hash < 0 ? line : line.substring(0, hash);
        return body.trim();
    }

    private record Header(int version, String namespace) {
    }

    private static Header parseHeader(String line, int lineNumber) {
        String[] tokens = line.split("\\s+");
        if (tokens.length != 3 || !"classTweaker".equals(tokens[0])) {
            throw new IllegalArgumentException("Line " + lineNumber
                    + ": expected `classTweaker v1 official` header but got: " + line);
        }
        int parsedVersion;
        try {
            parsedVersion = parseVersionToken(tokens[1]);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Line " + lineNumber + ": " + e.getMessage(), e);
        }
        String namespace = tokens[2];
        if (!"official".equals(namespace)) {
            throw new IllegalArgumentException("Line " + lineNumber
                    + ": Allay only accepts the `official` namespace (SPEC §5.17.1 — Class Tweakers "
                    + "use `official` for non-obfuscated Mojang names). Got `" + namespace + "`.");
        }
        return new Header(parsedVersion, namespace);
    }

    private static int parseVersionToken(String token) {
        if (token.length() != 2 || token.charAt(0) != 'v') {
            throw new IllegalArgumentException(
                    "Version token must look like `v1` (expected header: "
                            + "`classTweaker v1 official`). Got `" + token + "`.");
        }
        char digit = token.charAt(1);
        if (digit != '1') {
            throw new IllegalArgumentException(
                    "Only `v1` ClassTweaker version is currently supported. Got `" + token + "`.");
        }
        return digit - '0';
    }

    private static ClassTweaker.Entry parseDirective(String line, int lineNumber) {
        String[] tokens = line.split("\\s+");
        if (tokens.length < 2) {
            throw new IllegalArgumentException("Line " + lineNumber
                    + ": directive needs at least 2 tokens. Got: " + line);
        }
        DirectiveSpec spec = parseDirectiveKeyword(tokens[0], lineNumber);
        try {
            switch (spec.directive) {
                case ACCESSIBLE, EXTENDABLE, MUTABLE -> {
                    return parseAccessLikeDirective(spec, tokens, lineNumber);
                }
                case INJECT_INTERFACE -> {
                    return parseInjectInterface(spec, tokens, lineNumber);
                }
                case EXTEND_ENUM -> {
                    return parseExtendEnum(spec, tokens, lineNumber);
                }
            }
            throw new IllegalStateException("Unreachable — every Directive handled above.");
        } catch (IllegalArgumentException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("Line ")) {
                throw e;
            }
            throw new IllegalArgumentException("Line " + lineNumber + ": " + e.getMessage(), e);
        }
    }

    private record DirectiveSpec(ClassTweaker.Directive directive, boolean transitive) {
    }

    private static DirectiveSpec parseDirectiveKeyword(String token, int lineNumber) {
        boolean transitive = false;
        String remainder = token;
        if (token.startsWith("transitive-")) {
            transitive = true;
            remainder = token.substring("transitive-".length());
        }
        ClassTweaker.Directive directive = switch (remainder) {
            case "accessible" -> ClassTweaker.Directive.ACCESSIBLE;
            case "extendable" -> ClassTweaker.Directive.EXTENDABLE;
            case "mutable" -> ClassTweaker.Directive.MUTABLE;
            case "inject-interface" -> ClassTweaker.Directive.INJECT_INTERFACE;
            case "extend-enum" -> ClassTweaker.Directive.EXTEND_ENUM;
            default -> throw new IllegalArgumentException("Line " + lineNumber
                    + ": unknown directive `" + token + "` (expected accessible / extendable / "
                    + "mutable / inject-interface / extend-enum, optionally prefixed `transitive-`).");
        };
        return new DirectiveSpec(directive, transitive);
    }

    private static ClassTweaker.Entry parseAccessLikeDirective(
            DirectiveSpec spec, String[] tokens, int lineNumber) {
        if (tokens.length < 3) {
            throw new IllegalArgumentException("access directive needs `<access> <type> <target>`. Got: "
                    + String.join(" ", tokens));
        }
        String type = tokens[1];
        return switch (type) {
            case "class" -> {
                if (tokens.length != 3) {
                    throw new IllegalArgumentException(
                            "class directive expects 3 tokens `<access> class <internal-name>`. "
                                    + "Got " + tokens.length + ".");
                }
                yield new ClassTweaker.Entry(spec.directive, spec.transitive,
                        new ClassTweaker.ClassTarget(tokens[2]));
            }
            case "field" -> {
                if (tokens.length != 5) {
                    throw new IllegalArgumentException(
                            "field directive expects 5 tokens `<access> field <owner> <name> <descriptor>`. "
                                    + "Got " + tokens.length + ".");
                }
                yield new ClassTweaker.Entry(spec.directive, spec.transitive,
                        new ClassTweaker.FieldTarget(tokens[2], tokens[3], tokens[4]));
            }
            case "method" -> {
                if (tokens.length != 5) {
                    throw new IllegalArgumentException(
                            "method directive expects 5 tokens `<access> method <owner> <name> <descriptor>`. "
                                    + "Got " + tokens.length + ".");
                }
                yield new ClassTweaker.Entry(spec.directive, spec.transitive,
                        new ClassTweaker.MethodTarget(tokens[2], tokens[3], tokens[4]));
            }
            default -> throw new IllegalArgumentException(
                    "unknown target kind `" + type + "` (expected class/field/method).");
        };
    }

    private static ClassTweaker.Entry parseInjectInterface(
            DirectiveSpec spec, String[] tokens, int lineNumber) {
        if (tokens.length != 3) {
            throw new IllegalArgumentException(
                    "inject-interface expects 3 tokens `inject-interface <targetClass> <interfaceClass>"
                            + "[<generic-signature>]`. Got " + tokens.length + ".");
        }
        String targetClass = tokens[1];
        // The interface token may carry an optional `<…>` generic-
        // signature suffix per the Fabric spec; split on the first
        // angle bracket. Empty signature when none present.
        String interfaceToken = tokens[2];
        int lt = interfaceToken.indexOf('<');
        String interfaceClass;
        String genericSignature;
        if (lt < 0) {
            interfaceClass = interfaceToken;
            genericSignature = "";
        } else {
            interfaceClass = interfaceToken.substring(0, lt);
            genericSignature = interfaceToken.substring(lt);
        }
        return new ClassTweaker.Entry(spec.directive, spec.transitive,
                new ClassTweaker.InterfaceInjectionTarget(targetClass, interfaceClass, genericSignature));
    }

    private static ClassTweaker.Entry parseExtendEnum(
            DirectiveSpec spec, String[] tokens, int lineNumber) {
        if (tokens.length != 3) {
            throw new IllegalArgumentException(
                    "extend-enum expects 3 tokens `extend-enum <targetEnum> <CONSTANT_NAME>` "
                            + "(v1 spec does not support constructor arguments). Got "
                            + tokens.length + ".");
        }
        return new ClassTweaker.Entry(spec.directive, spec.transitive,
                new ClassTweaker.EnumExtensionTarget(tokens[1], tokens[2]));
    }
}
