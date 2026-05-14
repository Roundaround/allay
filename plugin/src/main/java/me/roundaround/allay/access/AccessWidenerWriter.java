package me.roundaround.allay.access;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Emit Fabric AccessWidener text from an {@link AccessWidener} model.
 * Used by SPEC §5.17.5 — when bundling libraries, the consumer's AW is
 * merged with each library's AW and the union must be re-emitted as a
 * single canonical AW for Fabric / Quilt output. The no-library case
 * skips this writer entirely; the consumer's source AW is copied
 * verbatim, preserving original formatting + comments (SPEC §5.17.2).
 *
 * <h2>Output shape</h2>
 *
 * <pre>
 * accessWidener v{version} {namespace}
 * {directive} class {internalName}
 * {directive} field {owner} {name} {desc}
 * {directive} method {owner} {name} {desc}
 * </pre>
 *
 * Directives are emitted in entry order. Identical AW lines are deduped
 * silently. {@code transitive-} prefix is emitted when
 * {@link AccessWidener.Entry#transitive()} is true; the parser rejected
 * v1 inputs that used it, so emission of a transitive entry on a
 * resulting v1 widener is a programming error and throws.
 */
public final class AccessWidenerWriter {

    private AccessWidenerWriter() {
    }

    /**
     * Render an {@link AccessWidener} as canonical AW text. The output
     * always ends with a trailing newline if non-empty, matching the
     * Fabric Loader reader's idempotent re-parse behavior.
     */
    public static String write(AccessWidener aw) {
        StringBuilder out = new StringBuilder();
        out.append("accessWidener v").append(aw.version()).append(' ').append(aw.namespace()).append('\n');
        List<String> lines = new ArrayList<>();
        for (AccessWidener.Entry entry : aw.entries()) {
            lines.add(renderLine(entry, aw.version()));
        }
        for (String line : new LinkedHashSet<>(lines)) {
            out.append(line).append('\n');
        }
        return out.toString();
    }

    /**
     * Render a single directive line. Header-less by design — the
     * caller is responsible for the header.
     */
    static String renderLine(AccessWidener.Entry entry, int version) {
        if (entry.transitive() && version < 2) {
            throw new IllegalStateException(
                    "Cannot emit a `transitive-` directive on a v" + version + " AccessWidener; "
                            + "transitive is a v2 feature.");
        }
        StringBuilder line = new StringBuilder();
        if (entry.transitive()) {
            line.append("transitive-");
        }
        line.append(accessKeyword(entry.access())).append(' ');
        AccessWidener.Target t = entry.target();
        if (t instanceof AccessWidener.ClassTarget c) {
            line.append("class ").append(c.name());
        } else if (t instanceof AccessWidener.FieldTarget f) {
            line.append("field ").append(f.owner()).append(' ').append(f.name()).append(' ').append(f.desc());
        } else if (t instanceof AccessWidener.MethodTarget m) {
            line.append("method ").append(m.owner()).append(' ').append(m.name()).append(' ').append(m.desc());
        } else {
            throw new IllegalStateException("Unhandled target subtype: " + t.getClass());
        }
        return line.toString();
    }

    private static String accessKeyword(AccessWidener.Access access) {
        return switch (access) {
            case ACCESSIBLE -> "accessible";
            case EXTENDABLE -> "extendable";
            case MUTABLE -> "mutable";
        };
    }
}
