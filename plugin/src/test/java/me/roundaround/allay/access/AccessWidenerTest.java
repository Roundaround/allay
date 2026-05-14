package me.roundaround.allay.access;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccessWidenerTest {

    @Test
    void recordRejectsUnsupportedVersion() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> new AccessWidener(3, "named", List.of()));
        assertTrue(ex.getMessage().contains("version 3"));
    }

    @Test
    void entryRejectsExtendableOnField() {
        // The combination rules enforce the AW spec at the model layer,
        // so library-merge or programmatic construction can't sneak
        // invalid combos through.
        assertThrows(IllegalArgumentException.class,
                () -> new AccessWidener.Entry(AccessWidener.Access.EXTENDABLE, false,
                        new AccessWidener.FieldTarget("X", "y", "I")));
    }

    @Test
    void entryRejectsMutableOnClass() {
        assertThrows(IllegalArgumentException.class,
                () -> new AccessWidener.Entry(AccessWidener.Access.MUTABLE, false,
                        new AccessWidener.ClassTarget("X")));
    }

    @Test
    void entryRejectsMutableOnMethod() {
        assertThrows(IllegalArgumentException.class,
                () -> new AccessWidener.Entry(AccessWidener.Access.MUTABLE, false,
                        new AccessWidener.MethodTarget("X", "y", "()V")));
    }

    @Test
    void unionDedupesEntriesByCanonicalKey() {
        AccessWidener a = new AccessWidener(2, "named", List.of(
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.ClassTarget("net/example/Foo"))));
        AccessWidener b = new AccessWidener(2, "named", List.of(
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.ClassTarget("net/example/Foo"))));
        AccessWidener merged = AccessWidener.union(List.of(a, b));
        assertEquals(1, merged.entries().size(),
                "Identical entries from two sources dedupe to one.");
    }

    @Test
    void unionPromotesToTransitiveIfAnySourceWasTransitive() {
        // Library says "transitive", consumer says non-transitive — the
        // merged entry is transitive (the more permissive wins).
        AccessWidener consumer = new AccessWidener(2, "named", List.of(
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.ClassTarget("net/example/Foo"))));
        AccessWidener library = new AccessWidener(2, "named", List.of(
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, true,
                        new AccessWidener.ClassTarget("net/example/Foo"))));
        AccessWidener merged = AccessWidener.union(List.of(consumer, library));
        assertEquals(1, merged.entries().size());
        assertTrue(merged.entries().get(0).transitive(),
                "Transitive wins on merge.");
    }

    @Test
    void unionPreservesOrthogonalFlagsAsSeparateEntries() {
        // accessible + extendable on the same class are TWO entries
        // (different canonical keys); union preserves both.
        AccessWidener consumer = new AccessWidener(2, "named", List.of(
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.ClassTarget("net/example/Foo"))));
        AccessWidener library = new AccessWidener(2, "named", List.of(
                new AccessWidener.Entry(AccessWidener.Access.EXTENDABLE, false,
                        new AccessWidener.ClassTarget("net/example/Foo"))));
        AccessWidener merged = AccessWidener.union(List.of(consumer, library));
        assertEquals(2, merged.entries().size());
    }

    @Test
    void unionFailsOnMismatchedNamespaces() {
        // Allay's parser already rejects non-`named` namespaces, so this
        // case can only arise from programmatic construction. The merge
        // path still validates as a defensive measure.
        AccessWidener a = new AccessWidener(2, "named", List.of());
        AccessWidener b = new AccessWidener(2, "intermediary", List.of());
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidener.union(List.of(a, b)));
        assertTrue(ex.getMessage().contains("named"));
        assertTrue(ex.getMessage().contains("intermediary"));
    }

    @Test
    void unionVersionIsTheMaxAcrossSources() {
        // v1 + v2 → v2 (v1 features are a strict subset of v2).
        AccessWidener v1 = new AccessWidener(1, "named", List.of());
        AccessWidener v2 = new AccessWidener(2, "named", List.of());
        assertEquals(2, AccessWidener.union(List.of(v1, v2)).version());
        assertEquals(2, AccessWidener.union(List.of(v2, v1)).version());
    }

    @Test
    void unionRejectsEmptySourceList() {
        assertThrows(IllegalArgumentException.class,
                () -> AccessWidener.union(List.of()));
    }

    @Test
    void canonicalKeyDifferentiatesByDirectiveAndTarget() {
        // Same target, different access → different keys.
        AccessWidener.Entry a = new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, false,
                new AccessWidener.ClassTarget("X"));
        AccessWidener.Entry b = new AccessWidener.Entry(AccessWidener.Access.EXTENDABLE, false,
                new AccessWidener.ClassTarget("X"));
        assertTrue(!AccessWidener.canonicalKey(a).equals(AccessWidener.canonicalKey(b)));
        // Same access + target but different transitive flag → SAME key
        // (transitive is OR-merged within the same canonical entry).
        AccessWidener.Entry aTransitive = new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, true,
                new AccessWidener.ClassTarget("X"));
        assertEquals(AccessWidener.canonicalKey(a), AccessWidener.canonicalKey(aTransitive));
    }
}
