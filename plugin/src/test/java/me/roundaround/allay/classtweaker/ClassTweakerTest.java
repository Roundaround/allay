package me.roundaround.allay.classtweaker;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassTweakerTest {

    @Test
    void recordRejectsUnsupportedVersion() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> new ClassTweaker(2, "official", List.of()));
        assertTrue(ex.getMessage().contains("version 2"));
    }

    @Test
    void entryRejectsExtendableOnField() {
        // The combination rules enforce the spec at the model layer, so
        // library-merge or programmatic construction can't sneak invalid
        // combos through.
        assertThrows(IllegalArgumentException.class,
                () -> new ClassTweaker.Entry(ClassTweaker.Directive.EXTENDABLE, false,
                        new ClassTweaker.FieldTarget("X", "y", "I")));
    }

    @Test
    void entryRejectsMutableOnClass() {
        assertThrows(IllegalArgumentException.class,
                () -> new ClassTweaker.Entry(ClassTweaker.Directive.MUTABLE, false,
                        new ClassTweaker.ClassTarget("X")));
    }

    @Test
    void entryRejectsMutableOnMethod() {
        assertThrows(IllegalArgumentException.class,
                () -> new ClassTweaker.Entry(ClassTweaker.Directive.MUTABLE, false,
                        new ClassTweaker.MethodTarget("X", "y", "()V")));
    }

    @Test
    void entryRejectsInjectInterfaceOnClassTarget() {
        // INJECT_INTERFACE requires its own InterfaceInjectionTarget — the
        // structural directives don't compose with the visibility-modifier
        // target shapes.
        assertThrows(IllegalArgumentException.class,
                () -> new ClassTweaker.Entry(ClassTweaker.Directive.INJECT_INTERFACE, false,
                        new ClassTweaker.ClassTarget("X")));
    }

    @Test
    void entryRejectsExtendEnumOnFieldTarget() {
        assertThrows(IllegalArgumentException.class,
                () -> new ClassTweaker.Entry(ClassTweaker.Directive.EXTEND_ENUM, false,
                        new ClassTweaker.FieldTarget("X", "y", "I")));
    }

    @Test
    void entryAcceptsInjectInterfaceWithCorrectTarget() {
        ClassTweaker.Entry entry = new ClassTweaker.Entry(
                ClassTweaker.Directive.INJECT_INTERFACE, false,
                new ClassTweaker.InterfaceInjectionTarget("net/example/Foo", "com/example/MyInterface", ""));
        assertEquals(ClassTweaker.Directive.INJECT_INTERFACE, entry.directive());
    }

    @Test
    void entryAcceptsExtendEnumWithCorrectTarget() {
        ClassTweaker.Entry entry = new ClassTweaker.Entry(
                ClassTweaker.Directive.EXTEND_ENUM, false,
                new ClassTweaker.EnumExtensionTarget("net/example/MyEnum", "NEW_CONSTANT"));
        assertEquals(ClassTweaker.Directive.EXTEND_ENUM, entry.directive());
    }

    @Test
    void unionDedupesEntriesByCanonicalKey() {
        ClassTweaker a = new ClassTweaker(1, "official", List.of(
                new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.ClassTarget("net/example/Foo"))));
        ClassTweaker b = new ClassTweaker(1, "official", List.of(
                new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.ClassTarget("net/example/Foo"))));
        ClassTweaker merged = ClassTweaker.union(List.of(a, b));
        assertEquals(1, merged.entries().size(),
                "Identical entries from two sources dedupe to one.");
    }

    @Test
    void unionPromotesToTransitiveIfAnySourceWasTransitive() {
        // Library says "transitive", consumer says non-transitive — the
        // merged entry is transitive (the more permissive wins).
        ClassTweaker consumer = new ClassTweaker(1, "official", List.of(
                new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.ClassTarget("net/example/Foo"))));
        ClassTweaker library = new ClassTweaker(1, "official", List.of(
                new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, true,
                        new ClassTweaker.ClassTarget("net/example/Foo"))));
        ClassTweaker merged = ClassTweaker.union(List.of(consumer, library));
        assertEquals(1, merged.entries().size());
        assertTrue(merged.entries().get(0).transitive(), "Transitive wins on merge.");
    }

    @Test
    void unionPreservesOrthogonalFlagsAsSeparateEntries() {
        // accessible + extendable on the same class are TWO entries
        // (different canonical keys); union preserves both.
        ClassTweaker consumer = new ClassTweaker(1, "official", List.of(
                new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.ClassTarget("net/example/Foo"))));
        ClassTweaker library = new ClassTweaker(1, "official", List.of(
                new ClassTweaker.Entry(ClassTweaker.Directive.EXTENDABLE, false,
                        new ClassTweaker.ClassTarget("net/example/Foo"))));
        ClassTweaker merged = ClassTweaker.union(List.of(consumer, library));
        assertEquals(2, merged.entries().size());
    }

    @Test
    void unionFailsOnMismatchedNamespaces() {
        ClassTweaker a = new ClassTweaker(1, "official", List.of());
        ClassTweaker b = new ClassTweaker(1, "intermediary", List.of());
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ClassTweaker.union(List.of(a, b)));
        assertTrue(ex.getMessage().contains("official"));
        assertTrue(ex.getMessage().contains("intermediary"));
    }

    @Test
    void unionRejectsEmptySourceList() {
        assertThrows(IllegalArgumentException.class,
                () -> ClassTweaker.union(List.of()));
    }

    @Test
    void canonicalKeyDifferentiatesByDirectiveAndTarget() {
        // Same target, different directive → different keys.
        ClassTweaker.Entry a = new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, false,
                new ClassTweaker.ClassTarget("X"));
        ClassTweaker.Entry b = new ClassTweaker.Entry(ClassTweaker.Directive.EXTENDABLE, false,
                new ClassTweaker.ClassTarget("X"));
        assertTrue(!ClassTweaker.canonicalKey(a).equals(ClassTweaker.canonicalKey(b)));

        // Same directive + target, different transitive flag → SAME key
        // (transitive is OR-merged within the same canonical entry).
        ClassTweaker.Entry aTransitive = new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, true,
                new ClassTweaker.ClassTarget("X"));
        assertEquals(ClassTweaker.canonicalKey(a), ClassTweaker.canonicalKey(aTransitive));
    }

    @Test
    void canonicalKeyDistinguishesInjectInterfaceByTargetAndInterfaceAndSignature() {
        ClassTweaker.Entry a = new ClassTweaker.Entry(ClassTweaker.Directive.INJECT_INTERFACE, false,
                new ClassTweaker.InterfaceInjectionTarget("X", "I", ""));
        ClassTweaker.Entry b = new ClassTweaker.Entry(ClassTweaker.Directive.INJECT_INTERFACE, false,
                new ClassTweaker.InterfaceInjectionTarget("X", "I", "<Ljava/lang/String;>"));
        assertTrue(!ClassTweaker.canonicalKey(a).equals(ClassTweaker.canonicalKey(b)),
                "Different generic signatures are distinct entries.");
    }

    @Test
    void canonicalKeyDistinguishesExtendEnumByTargetAndConstant() {
        ClassTweaker.Entry a = new ClassTweaker.Entry(ClassTweaker.Directive.EXTEND_ENUM, false,
                new ClassTweaker.EnumExtensionTarget("X", "A"));
        ClassTweaker.Entry b = new ClassTweaker.Entry(ClassTweaker.Directive.EXTEND_ENUM, false,
                new ClassTweaker.EnumExtensionTarget("X", "B"));
        assertTrue(!ClassTweaker.canonicalKey(a).equals(ClassTweaker.canonicalKey(b)));
    }
}
