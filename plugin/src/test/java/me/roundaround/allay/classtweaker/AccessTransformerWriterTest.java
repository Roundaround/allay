package me.roundaround.allay.classtweaker;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises SPEC §5.17.2 translation table edge-by-edge, plus the
 * §5.17.7 Fabric-only skip behavior. Three load-bearing edges:
 * <ul>
 *   <li>paired-flag merge collapses {@code accessible} + {@code extendable}
 *       on the same class to a single {@code public-f} line;</li>
 *   <li>strip-final-only directives ({@code mutable}, {@code extendable})
 *       still emit {@code public-f} on AT due to the AT format's
 *       inability to strip-final-only;</li>
 *   <li>{@code inject-interface} and {@code extend-enum} are silently
 *       skipped because AT has no analog.</li>
 * </ul>
 */
class AccessTransformerWriterTest {

    @Test
    void accessibleClassToPublic() {
        String at = translate(entry(ClassTweaker.Directive.ACCESSIBLE, false,
                new ClassTweaker.ClassTarget("net/example/Foo")));
        assertEquals("public net.example.Foo\n", at);
    }

    @Test
    void extendableClassToPublicF() {
        String at = translate(entry(ClassTweaker.Directive.EXTENDABLE, false,
                new ClassTweaker.ClassTarget("net/example/Foo")));
        assertEquals("public-f net.example.Foo\n", at);
    }

    @Test
    void accessibleAndExtendableClassCollapseToSinglePublicF() {
        // SPEC §5.17.2 paired-flag merge: AT can't have two lines for the
        // same target, so the translator collapses to one `public-f X`.
        String at = translate(
                entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.ClassTarget("net/example/Foo")),
                entry(ClassTweaker.Directive.EXTENDABLE, false,
                        new ClassTweaker.ClassTarget("net/example/Foo")));
        assertEquals("public-f net.example.Foo\n", at);
        assertFalse(at.contains("public net.example.Foo\n"),
                "Paired-flag merge replaces the bare public line: " + at);
    }

    @Test
    void accessibleFieldDropsDescriptorOnAt() {
        // SPEC §5.17.2: AT identifies a field by name alone (Java forbids
        // field overload), so the class-tweaker descriptor is dropped.
        String at = translate(entry(ClassTweaker.Directive.ACCESSIBLE, false,
                new ClassTweaker.FieldTarget("net/example/Foo", "bar", "I")));
        assertEquals("public net.example.Foo bar\n", at);
    }

    @Test
    void mutableFieldToPublicF() {
        String at = translate(entry(ClassTweaker.Directive.MUTABLE, false,
                new ClassTweaker.FieldTarget("net/example/Foo", "bar", "I")));
        assertEquals("public-f net.example.Foo bar\n", at);
    }

    @Test
    void accessibleAndMutableFieldCollapseToSinglePublicF() {
        String at = translate(
                entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.FieldTarget("net/example/Foo", "bar", "I")),
                entry(ClassTweaker.Directive.MUTABLE, false,
                        new ClassTweaker.FieldTarget("net/example/Foo", "bar", "I")));
        assertEquals("public-f net.example.Foo bar\n", at);
    }

    @Test
    void accessibleMethodConcatenatesDescriptorOntoName() {
        // SPEC §5.17.2: methods concatenate desc onto name on AT
        // (class tweaker: `tick ()V` → AT: `tick()V`).
        String at = translate(entry(ClassTweaker.Directive.ACCESSIBLE, false,
                new ClassTweaker.MethodTarget("net/example/Foo", "tick", "()V")));
        assertEquals("public net.example.Foo tick()V\n", at);
    }

    @Test
    void extendableMethodToPublicFWithConcatenatedDescriptor() {
        String at = translate(entry(ClassTweaker.Directive.EXTENDABLE, false,
                new ClassTweaker.MethodTarget("net/example/Foo", "tick", "(IZ)Ljava/lang/String;")));
        assertEquals("public-f net.example.Foo tick(IZ)Ljava/lang/String;\n", at);
    }

    @Test
    void mutableOnlyFieldStillProducesPublicF_AtAsymmetry() {
        // SPEC §5.17.2 AT asymmetry: AT can't strip final without setting
        // visibility, so mutable-only emits public-f.
        String at = translate(entry(ClassTweaker.Directive.MUTABLE, false,
                new ClassTweaker.FieldTarget("net/example/Foo", "bar", "I")));
        assertEquals("public-f net.example.Foo bar\n", at);
    }

    @Test
    void extendableOnlyMethodStillProducesPublicF_AtAsymmetry() {
        String at = translate(entry(ClassTweaker.Directive.EXTENDABLE, false,
                new ClassTweaker.MethodTarget("net/example/Foo", "tick", "()V")));
        assertEquals("public-f net.example.Foo tick()V\n", at);
    }

    @Test
    void transitivePrefixDroppedOnAtSide() {
        // SPEC §5.17.2: AT has no transitivity. Prefix dropped silently.
        String at = translate(entry(ClassTweaker.Directive.ACCESSIBLE, true,
                new ClassTweaker.ClassTarget("net/example/Foo")));
        assertEquals("public net.example.Foo\n", at);
    }

    @Test
    void injectInterfaceSkippedOnAt_FabricOnlyDirective() {
        // SPEC §5.17.7: inject-interface has no AT analog. Skipped from
        // AT output entirely — no warning, no error, no line emitted.
        // The directive remains on the ClassTweaker model so library
        // merging still sees it on the Fabric / Quilt side.
        String at = translate(entry(ClassTweaker.Directive.INJECT_INTERFACE, false,
                new ClassTweaker.InterfaceInjectionTarget("net/example/Foo",
                        "com/example/MyInterface", "")));
        assertEquals("", at,
                "inject-interface alone produces empty AT output (Fabric-only directive).");
    }

    @Test
    void extendEnumSkippedOnAt_FabricOnlyDirective() {
        // SPEC §5.17.7: extend-enum has no AT analog. Skipped silently.
        String at = translate(entry(ClassTweaker.Directive.EXTEND_ENUM, false,
                new ClassTweaker.EnumExtensionTarget("net/example/MyEnum", "NEW_CONSTANT")));
        assertEquals("", at,
                "extend-enum alone produces empty AT output (Fabric-only directive).");
    }

    @Test
    void mixedDirectivesEmitOnlyAtCompatibleOnes() {
        // A class tweaker with a mix of access-like directives + the two
        // Fabric-only ones: AT output contains only the access-like
        // entries' translations.
        String at = translate(
                entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.ClassTarget("net/example/Foo")),
                entry(ClassTweaker.Directive.INJECT_INTERFACE, false,
                        new ClassTweaker.InterfaceInjectionTarget("net/example/Foo",
                                "com/example/MyInterface", "")),
                entry(ClassTweaker.Directive.EXTEND_ENUM, false,
                        new ClassTweaker.EnumExtensionTarget("net/example/MyEnum", "CONST")),
                entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.FieldTarget("net/example/Foo", "bar", "I")));
        assertEquals("""
                public net.example.Foo
                public net.example.Foo bar
                """, at);
    }

    @Test
    void multipleTargetsEmitInSourceOrder() {
        String at = translate(
                entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.ClassTarget("net/example/A")),
                entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.ClassTarget("net/example/B")),
                entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.ClassTarget("net/example/C")));
        assertEquals("""
                public net.example.A
                public net.example.B
                public net.example.C
                """, at);
    }

    @Test
    void identicalAtLinesDedupedSilently() {
        String at = translate(
                entry(ClassTweaker.Directive.MUTABLE, false,
                        new ClassTweaker.FieldTarget("net/example/Foo", "bar", "I")),
                entry(ClassTweaker.Directive.MUTABLE, false,
                        new ClassTweaker.FieldTarget("net/example/Foo", "bar", "I")));
        assertEquals("public-f net.example.Foo bar\n", at);
    }

    @Test
    void emptyClassTweakerEmitsEmptyAt() {
        String at = AccessTransformerWriter.write(
                new ClassTweaker(1, "official", List.of()));
        assertEquals("", at);
    }

    @Test
    void slashesConvertedToDotsEvenForNestedClasses() {
        String at = translate(entry(ClassTweaker.Directive.ACCESSIBLE, false,
                new ClassTweaker.ClassTarget("net/example/Foo$Inner")));
        assertEquals("public net.example.Foo$Inner\n", at);
        assertTrue(at.contains("$Inner"), "Inner-class separator preserved.");
    }

    private static ClassTweaker.Entry entry(ClassTweaker.Directive directive, boolean transitive,
                                             ClassTweaker.Target target) {
        return new ClassTweaker.Entry(directive, transitive, target);
    }

    private static String translate(ClassTweaker.Entry... entries) {
        return AccessTransformerWriter.write(
                new ClassTweaker(1, "official", List.of(entries)));
    }
}
