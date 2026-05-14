package me.roundaround.allay.access;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises SPEC §5.17.2 translation table edge-by-edge. The combined
 * accessible+strip-final paths (paired-flag merge) and strip-final-only
 * paths (AT asymmetry — public-f without an explicit public companion)
 * are the load-bearing checks because they're the two places the AW →
 * AT translation isn't a 1:1 line mapping.
 */
class AccessTransformerWriterTest {

    @Test
    void accessibleClassToPublic() {
        String at = translate(entry(AccessWidener.Access.ACCESSIBLE, false,
                new AccessWidener.ClassTarget("net/example/Foo")));
        assertEquals("public net.example.Foo\n", at);
    }

    @Test
    void extendableClassToPublicF() {
        String at = translate(entry(AccessWidener.Access.EXTENDABLE, false,
                new AccessWidener.ClassTarget("net/example/Foo")));
        assertEquals("public-f net.example.Foo\n", at);
    }

    @Test
    void accessibleAndExtendableClassCollapseToSinglePublicF() {
        // SPEC §5.17.2 paired-flag merge: AT can't have two lines for the
        // same target (`public X` + `public-f X` would conflict), so the
        // translator collapses to one `public-f X` line.
        String at = translate(
                entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.ClassTarget("net/example/Foo")),
                entry(AccessWidener.Access.EXTENDABLE, false,
                        new AccessWidener.ClassTarget("net/example/Foo")));
        assertEquals("public-f net.example.Foo\n", at);
        // The "public " line must not also appear.
        assertFalse(at.contains("public net.example.Foo\n"),
                "Paired-flag merge replaces the bare public line: " + at);
    }

    @Test
    void accessibleFieldDropsDescriptorOnAt() {
        // SPEC §5.17.2: AT identifies a field by name alone (Java forbids
        // field overload), so the AW descriptor is intentionally dropped.
        String at = translate(entry(AccessWidener.Access.ACCESSIBLE, false,
                new AccessWidener.FieldTarget("net/example/Foo", "bar", "I")));
        assertEquals("public net.example.Foo bar\n", at);
    }

    @Test
    void mutableFieldToPublicF() {
        String at = translate(entry(AccessWidener.Access.MUTABLE, false,
                new AccessWidener.FieldTarget("net/example/Foo", "bar", "I")));
        assertEquals("public-f net.example.Foo bar\n", at);
    }

    @Test
    void accessibleAndMutableFieldCollapseToSinglePublicF() {
        String at = translate(
                entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.FieldTarget("net/example/Foo", "bar", "I")),
                entry(AccessWidener.Access.MUTABLE, false,
                        new AccessWidener.FieldTarget("net/example/Foo", "bar", "I")));
        assertEquals("public-f net.example.Foo bar\n", at);
    }

    @Test
    void accessibleMethodConcatenatesDescriptorOntoName() {
        // SPEC §5.17.2: methods concatenate desc onto name on AT
        // (AW: `tick ()V` → AT: `tick()V`).
        String at = translate(entry(AccessWidener.Access.ACCESSIBLE, false,
                new AccessWidener.MethodTarget("net/example/Foo", "tick", "()V")));
        assertEquals("public net.example.Foo tick()V\n", at);
    }

    @Test
    void extendableMethodToPublicFWithConcatenatedDescriptor() {
        String at = translate(entry(AccessWidener.Access.EXTENDABLE, false,
                new AccessWidener.MethodTarget("net/example/Foo", "tick", "(IZ)Ljava/lang/String;")));
        assertEquals("public-f net.example.Foo tick(IZ)Ljava/lang/String;\n", at);
    }

    @Test
    void mutableOnlyFieldStillProducesPublicF_AtAsymmetry() {
        // SPEC §5.17.2 AT asymmetry: AT can't strip final without setting
        // visibility, so a "mutable-only" AW field (Fabric would NOT widen
        // visibility) still emits public-f on AT (widening visibility on
        // NeoForge / Forge). Documented asymmetry; unavoidable in AT.
        String at = translate(entry(AccessWidener.Access.MUTABLE, false,
                new AccessWidener.FieldTarget("net/example/Foo", "bar", "I")));
        assertEquals("public-f net.example.Foo bar\n", at);
    }

    @Test
    void extendableOnlyMethodStillProducesPublicF_AtAsymmetry() {
        String at = translate(entry(AccessWidener.Access.EXTENDABLE, false,
                new AccessWidener.MethodTarget("net/example/Foo", "tick", "()V")));
        assertEquals("public-f net.example.Foo tick()V\n", at);
    }

    @Test
    void transitivePrefixDroppedOnAtSide() {
        // SPEC §5.17.2 has no AT analog for the AW `transitive-` prefix —
        // AT has no concept of transitivity. The flag is silently dropped
        // on the AT side.
        String at = translate(entry(AccessWidener.Access.ACCESSIBLE, true,
                new AccessWidener.ClassTarget("net/example/Foo")));
        assertEquals("public net.example.Foo\n", at);
    }

    @Test
    void multipleTargetsEmitInSourceOrder() {
        String at = translate(
                entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.ClassTarget("net/example/A")),
                entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.ClassTarget("net/example/B")),
                entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.ClassTarget("net/example/C")));
        assertEquals("""
                public net.example.A
                public net.example.B
                public net.example.C
                """, at);
    }

    @Test
    void identicalAtLinesDedupedSilently() {
        // Two AW entries that translate to the same AT line (e.g. mutable
        // field + accessible field on the same target, both → `public-f`)
        // emit only one line.
        String at = translate(
                entry(AccessWidener.Access.MUTABLE, false,
                        new AccessWidener.FieldTarget("net/example/Foo", "bar", "I")),
                entry(AccessWidener.Access.MUTABLE, false,
                        new AccessWidener.FieldTarget("net/example/Foo", "bar", "I")));
        assertEquals("public-f net.example.Foo bar\n", at);
    }

    @Test
    void emptyAccessWidenerEmitsEmptyAt() {
        String at = AccessTransformerWriter.write(
                new AccessWidener(2, "named", List.of()));
        assertEquals("", at,
                "Empty AW produces empty AT (no header in AT format anyway).");
    }

    @Test
    void slashesConvertedToDotsEvenForNestedClasses() {
        // Inner / nested classes use `$` separators within the class name;
        // only the package separator (`/`) is rewritten.
        String at = translate(entry(AccessWidener.Access.ACCESSIBLE, false,
                new AccessWidener.ClassTarget("net/example/Foo$Inner")));
        assertEquals("public net.example.Foo$Inner\n", at);
    }

    private static AccessWidener.Entry entry(AccessWidener.Access access, boolean transitive,
                                              AccessWidener.Target target) {
        return new AccessWidener.Entry(access, transitive, target);
    }

    private static String translate(AccessWidener.Entry... entries) {
        return AccessTransformerWriter.write(
                new AccessWidener(2, "named", List.of(entries)));
    }
}
