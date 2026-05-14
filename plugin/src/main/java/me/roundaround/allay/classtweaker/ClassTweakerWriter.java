package me.roundaround.allay.classtweaker;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Emit Fabric Class Tweaker text from a {@link ClassTweaker} model.
 * Used by SPEC §5.17.5 when bundling libraries on Fabric / Quilt — the
 * consumer's class tweaker merges with each library's class tweaker and
 * the union must be re-emitted as a single canonical Class Tweaker for
 * Fabric / Quilt output. The no-library case skips this writer; the
 * consumer's source file is copied verbatim, preserving original
 * formatting + comments (SPEC §5.17.2).
 *
 * <h2>Output shape</h2>
 *
 * <pre>
 * classTweaker v{version} {namespace}
 * {directive} class {internalName}
 * {directive} field {owner} {name} {desc}
 * {directive} method {owner} {name} {desc}
 * inject-interface {targetClass} {interfaceClass}[{signature}]
 * extend-enum {targetEnum} {CONSTANT_NAME}
 * </pre>
 *
 * Directives emit in entry order; identical lines deduped silently.
 * {@code transitive-} prefix is emitted when
 * {@link ClassTweaker.Entry#transitive()} is true.
 */
public final class ClassTweakerWriter {

    private ClassTweakerWriter() {
    }

    /**
     * Render a {@link ClassTweaker} as canonical text. Output ends with
     * a trailing newline when non-empty for idempotent re-parse.
     */
    public static String write(ClassTweaker ct) {
        StringBuilder out = new StringBuilder();
        out.append("classTweaker v").append(ct.version()).append(' ').append(ct.namespace()).append('\n');
        List<String> lines = new ArrayList<>();
        for (ClassTweaker.Entry entry : ct.entries()) {
            lines.add(renderLine(entry));
        }
        for (String line : new LinkedHashSet<>(lines)) {
            out.append(line).append('\n');
        }
        return out.toString();
    }

    /** Render a single directive line. Caller owns the header. */
    static String renderLine(ClassTweaker.Entry entry) {
        StringBuilder line = new StringBuilder();
        if (entry.transitive()) {
            line.append("transitive-");
        }
        line.append(directiveKeyword(entry.directive()));
        // The access-like directives (accessible / extendable / mutable)
        // take a kind token (class / field / method); the structural
        // directives (inject-interface / extend-enum) don't — their
        // target arguments follow the keyword directly.
        ClassTweaker.Target t = entry.target();
        if (t instanceof ClassTweaker.ClassTarget c) {
            line.append(" class ").append(c.name());
        } else if (t instanceof ClassTweaker.FieldTarget f) {
            line.append(" field ").append(f.owner()).append(' ').append(f.name()).append(' ').append(f.desc());
        } else if (t instanceof ClassTweaker.MethodTarget m) {
            line.append(" method ").append(m.owner()).append(' ').append(m.name()).append(' ').append(m.desc());
        } else if (t instanceof ClassTweaker.InterfaceInjectionTarget i) {
            line.append(' ').append(i.targetClass()).append(' ')
                    .append(i.interfaceClass()).append(i.genericSignature());
        } else if (t instanceof ClassTweaker.EnumExtensionTarget e) {
            line.append(' ').append(e.targetEnum()).append(' ').append(e.constantName());
        } else {
            throw new IllegalStateException("Unhandled target subtype: " + t.getClass());
        }
        return line.toString();
    }

    private static String directiveKeyword(ClassTweaker.Directive directive) {
        return switch (directive) {
            case ACCESSIBLE -> "accessible";
            case EXTENDABLE -> "extendable";
            case MUTABLE -> "mutable";
            case INJECT_INTERFACE -> "inject-interface";
            case EXTEND_ENUM -> "extend-enum";
        };
    }
}
