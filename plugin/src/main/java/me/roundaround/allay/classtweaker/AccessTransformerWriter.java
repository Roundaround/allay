package me.roundaround.allay.classtweaker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Translate a {@link ClassTweaker} model to Forge / NeoForge AT text
 * per SPEC §5.17.2. Pure function — no I/O, no Gradle inputs.
 *
 * <h2>Translation rules</h2>
 *
 * Class names convert from class-tweaker slash-separated internal names
 * to AT's dot-separated FQNs ({@code net/example/Foo} →
 * {@code net.example.Foo}). Methods concatenate the JVM descriptor onto
 * the name (class tweaker: {@code tick ()V} → AT: {@code tick()V}).
 * Fields drop their descriptor on AT — Forge's AT format identifies a
 * field by name alone since Java forbids field overload.
 *
 * <h2>Fabric-only directives are silently skipped</h2>
 *
 * Per SPEC §5.17.7, three directives have no AT analog and are dropped
 * from AT output:
 *
 * <ul>
 *   <li>{@link ClassTweaker.Directive#INJECT_INTERFACE} — no AT line
 *       represents interface injection; use Allay's
 *       {@code @InjectedInterface} source-code annotation instead for a
 *       cross-loader path.</li>
 *   <li>{@link ClassTweaker.Directive#EXTEND_ENUM} — no AT analog and
 *       no cross-loader Allay surface today.</li>
 *   <li>The {@code transitive-} prefix on any directive — AT has no
 *       transitivity concept. The prefix is dropped; the underlying
 *       directive still emits if AT-supports it.</li>
 * </ul>
 *
 * The skipped entries remain on the {@link ClassTweaker} model so
 * library merging can still see them; only the AT writer drops them.
 *
 * <h2>AT asymmetry: paired-flag merge + sole-flag elevation</h2>
 *
 * AT can't strip final without also setting visibility — there's no
 * bare {@code -f} line. So a target that has both {@code accessible}
 * AND ({@code extendable} or {@code mutable}) collapses to a single
 * {@code public-f} line. A target with ONLY {@code extendable} or
 * {@code mutable} (no paired {@code accessible}) also emits
 * {@code public-f} — widening the AT-side visibility to public even
 * though the class tweaker source didn't ask to. SPEC §5.17.2
 * documents both cases as unavoidable consequences of the AT format.
 */
public final class AccessTransformerWriter {

    private AccessTransformerWriter() {
    }

    /** Translate the given ClassTweaker and return AT text. */
    public static String write(ClassTweaker ct) {
        Map<String, AccumulatedTarget> byTarget = new LinkedHashMap<>();
        for (ClassTweaker.Entry entry : ct.entries()) {
            if (isFabricOnly(entry.directive())) {
                continue;
            }
            String key = atTargetKey(entry);
            AccumulatedTarget acc = byTarget.computeIfAbsent(key,
                    k -> new AccumulatedTarget(atTargetText(entry)));
            switch (entry.directive()) {
                case ACCESSIBLE -> acc.accessible = true;
                case EXTENDABLE, MUTABLE -> acc.stripFinal = true;
                case INJECT_INTERFACE, EXTEND_ENUM -> {
                    // Defensive — already filtered above.
                }
            }
        }

        List<String> lines = new ArrayList<>();
        for (AccumulatedTarget acc : byTarget.values()) {
            String modifier = acc.stripFinal ? "public-f" : "public";
            lines.add(modifier + " " + acc.targetText);
        }
        // Dedupe identical AT lines defensively.
        List<String> dedup = new ArrayList<>(new LinkedHashSet<>(lines));
        return String.join("\n", dedup) + (dedup.isEmpty() ? "" : "\n");
    }

    /**
     * Identify directives that don't translate to AT. Used to filter
     * entries before the per-target accumulator pass.
     */
    private static boolean isFabricOnly(ClassTweaker.Directive directive) {
        return directive == ClassTweaker.Directive.INJECT_INTERFACE
                || directive == ClassTweaker.Directive.EXTEND_ENUM;
    }

    /**
     * Canonical AT-target key: the rendered target text after slashes-
     * to-dots conversion and (for methods) descriptor concatenation.
     */
    private static String atTargetKey(ClassTweaker.Entry entry) {
        return atTargetText(entry);
    }

    /**
     * The right-hand side of an AT line for the entry's target. Same
     * for every {@link ClassTweaker.Directive} applied to the same
     * target — the visibility modifier prefix is separate.
     */
    private static String atTargetText(ClassTweaker.Entry entry) {
        ClassTweaker.Target t = entry.target();
        if (t instanceof ClassTweaker.ClassTarget c) {
            return dots(c.name());
        }
        if (t instanceof ClassTweaker.FieldTarget f) {
            return dots(f.owner()) + " " + f.name();
        }
        if (t instanceof ClassTweaker.MethodTarget m) {
            return dots(m.owner()) + " " + m.name() + m.desc();
        }
        throw new IllegalStateException(
                "AccessTransformerWriter.atTargetText called on a Fabric-only target — "
                        + "the directive-filter should have skipped this entry already.");
    }

    private static String dots(String internalName) {
        return internalName.replace('/', '.');
    }

    private static final class AccumulatedTarget {
        final String targetText;
        boolean accessible;
        boolean stripFinal;

        AccumulatedTarget(String targetText) {
            this.targetText = targetText;
        }
    }
}
