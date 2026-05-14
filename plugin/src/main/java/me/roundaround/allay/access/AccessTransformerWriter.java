package me.roundaround.allay.access;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Translate an {@link AccessWidener} model to Forge / NeoForge AT text
 * per SPEC §5.17.2. Pure function — no I/O, no Gradle inputs.
 *
 * <h2>Translation rules</h2>
 *
 * Class names convert from AW's slash-separated internal names to AT's
 * dot-separated FQNs ({@code net/example/Foo} → {@code net.example.Foo}).
 * Methods concatenate the JVM descriptor onto the name (AW: {@code tick ()V}
 * → AT: {@code tick()V}). Fields drop their descriptor on AT — Forge's AT
 * format identifies a field by name alone since Java forbids field overload.
 *
 * <p>The full translation table from SPEC §5.17.2:
 *
 * <table>
 *   <caption>AW → AT translation</caption>
 *   <tr><th>AW directive</th><th>AT line</th></tr>
 *   <tr><td>{@code accessible class X}</td>          <td>{@code public X}</td></tr>
 *   <tr><td>{@code extendable class X}</td>          <td>{@code public-f X}</td></tr>
 *   <tr><td>{@code accessible field X y D}</td>      <td>{@code public X y}</td></tr>
 *   <tr><td>{@code mutable field X y D}</td>         <td>{@code public-f X y}</td></tr>
 *   <tr><td>{@code accessible method X y D}</td>     <td>{@code public X y(D)}</td></tr>
 *   <tr><td>{@code extendable method X y D}</td>     <td>{@code public-f X y(D)}</td></tr>
 * </table>
 *
 * <h2>AT asymmetry: paired-flag merge</h2>
 *
 * AT can't strip final without also setting visibility — there's no
 * {@code -f} line without a visibility modifier — so a target that AW
 * declares both {@code accessible} AND ({@code extendable} or
 * {@code mutable}) collapses to a single AT line with the modifier
 * elevated to {@code public-f}. The {@code public} line and the
 * {@code public-f} line would conflict on AT's side, so this merge is
 * mandatory rather than cosmetic.
 *
 * <h2>Strip-final-only entries</h2>
 *
 * A target that has ONLY {@code extendable} or {@code mutable} (no
 * paired {@code accessible}) still emits {@code public-f} on AT for the
 * same "no -f without modifier" reason. This widens the target's
 * visibility to public on the NeoForge / Forge side even though the AW
 * source didn't ask to — an unavoidable consequence of the AT format's
 * design. SPEC §5.17.2 documents this asymmetry; in practice
 * widening-to-public is the vast majority of real usage anyway.
 *
 * <h2>Ordering &amp; dedupe</h2>
 *
 * Output respects entry source order on first appearance. Duplicates
 * (same AT line text) are deduped silently. The {@code transitive-}
 * prefix from AW has no AT analog and is dropped.
 */
public final class AccessTransformerWriter {

    private AccessTransformerWriter() {
    }

    /** Translate the given AccessWidener and return AT text. */
    public static String write(AccessWidener aw) {
        // Group entries by canonical AT-target key so we can merge
        // accessible + flag-only entries for the same target into a
        // single public-f line per the SPEC §5.17.2 rules.
        Map<String, AccumulatedTarget> byTarget = new LinkedHashMap<>();
        for (AccessWidener.Entry entry : aw.entries()) {
            String key = atTargetKey(entry);
            AccumulatedTarget acc = byTarget.computeIfAbsent(key,
                    k -> new AccumulatedTarget(atTargetText(entry)));
            switch (entry.access()) {
                case ACCESSIBLE -> acc.accessible = true;
                case EXTENDABLE, MUTABLE -> acc.stripFinal = true;
            }
        }

        List<String> lines = new ArrayList<>();
        for (AccumulatedTarget acc : byTarget.values()) {
            String modifier = acc.stripFinal ? "public-f" : "public";
            lines.add(modifier + " " + acc.targetText);
        }
        // Dedupe identical AT lines — possible if two AW entries
        // canonicalized to different keys but rendered to the same AT
        // shape (shouldn't happen with the current key scheme, but the
        // guard is cheap and forward-compatible).
        List<String> dedup = new ArrayList<>(new java.util.LinkedHashSet<>(lines));
        return String.join("\n", dedup) + (dedup.isEmpty() ? "" : "\n");
    }

    /**
     * Canonical AT-target key: the rendered target text after slashes-
     * to-dots conversion and (for methods) descriptor concatenation.
     * Two entries with the same key collapse into one AT line.
     */
    private static String atTargetKey(AccessWidener.Entry entry) {
        return atTargetText(entry);
    }

    /**
     * The right-hand side of an AT line for the entry's target. Same
     * for every {@link AccessWidener.Access} value applied to the same
     * target — the visibility modifier prefix is separate.
     */
    private static String atTargetText(AccessWidener.Entry entry) {
        AccessWidener.Target t = entry.target();
        if (t instanceof AccessWidener.ClassTarget c) {
            return dots(c.name());
        }
        if (t instanceof AccessWidener.FieldTarget f) {
            return dots(f.owner()) + " " + f.name();
        }
        if (t instanceof AccessWidener.MethodTarget m) {
            return dots(m.owner()) + " " + m.name() + m.desc();
        }
        throw new IllegalStateException("Unhandled target subtype: " + t.getClass());
    }

    private static String dots(String internalName) {
        return internalName.replace('/', '.');
    }

    /**
     * Accumulator for entries that share an AT target. Captures the
     * pair (accessible / strip-final) so the final emit can collapse
     * to {@code public}, {@code public-f}, or skip if neither
     * applies (impossible today — every Access maps to one of the two
     * flags — but the boolean shape leaves room for future loosening).
     */
    private static final class AccumulatedTarget {
        final String targetText;
        boolean accessible;
        boolean stripFinal;

        AccumulatedTarget(String targetText) {
            this.targetText = targetText;
        }
    }
}
