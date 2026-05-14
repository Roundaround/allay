package me.roundaround.allay.classtweaker;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassTweakerParserTest {

    @Test
    void parsesV1HeaderAndAllAccessLikeDirectives() {
        String src = """
                classTweaker v1 official
                accessible class net/example/Foo
                accessible field net/example/Foo bar I
                accessible method net/example/Foo tick ()V
                """;
        ClassTweaker ct = ClassTweakerParser.parse(src);
        assertEquals(1, ct.version());
        assertEquals("official", ct.namespace());
        assertEquals(3, ct.entries().size());

        ClassTweaker.Entry cls = ct.entries().get(0);
        assertEquals(ClassTweaker.Directive.ACCESSIBLE, cls.directive());
        assertFalse(cls.transitive());
        assertEquals(new ClassTweaker.ClassTarget("net/example/Foo"), cls.target());

        ClassTweaker.Entry fld = ct.entries().get(1);
        assertEquals(new ClassTweaker.FieldTarget("net/example/Foo", "bar", "I"), fld.target());

        ClassTweaker.Entry mth = ct.entries().get(2);
        assertEquals(new ClassTweaker.MethodTarget("net/example/Foo", "tick", "()V"), mth.target());
    }

    @Test
    void parsesInjectInterfaceWithoutGenericSignature() {
        String src = """
                classTweaker v1 official
                inject-interface net/example/Foo com/example/MyInterface
                """;
        ClassTweaker ct = ClassTweakerParser.parse(src);
        assertEquals(1, ct.entries().size());
        ClassTweaker.Entry e = ct.entries().get(0);
        assertEquals(ClassTweaker.Directive.INJECT_INTERFACE, e.directive());

        ClassTweaker.InterfaceInjectionTarget t = (ClassTweaker.InterfaceInjectionTarget) e.target();
        assertEquals("net/example/Foo", t.targetClass());
        assertEquals("com/example/MyInterface", t.interfaceClass());
        assertEquals("", t.genericSignature());
    }

    @Test
    void parsesInjectInterfaceWithGenericSignature() {
        // Verbatim from the Fabric docs' generic-interface example.
        String src = """
                classTweaker v1 official
                inject-interface net/minecraft/world/level/material/FlowingFluid com/example/docs/interface_injection/GenericInterface<+Ljava/lang/String;[Ljava/lang/Boolean;>
                """;
        ClassTweaker ct = ClassTweakerParser.parse(src);
        ClassTweaker.InterfaceInjectionTarget t =
                (ClassTweaker.InterfaceInjectionTarget) ct.entries().get(0).target();
        assertEquals("net/minecraft/world/level/material/FlowingFluid", t.targetClass());
        assertEquals("com/example/docs/interface_injection/GenericInterface", t.interfaceClass());
        assertEquals("<+Ljava/lang/String;[Ljava/lang/Boolean;>", t.genericSignature());
    }

    @Test
    void parsesExtendEnum() {
        String src = """
                classTweaker v1 official
                extend-enum net/minecraft/world/inventory/RecipeBookType EXAMPLE_MOD_RECIPE_BOOK_TYPE
                """;
        ClassTweaker ct = ClassTweakerParser.parse(src);
        ClassTweaker.Entry e = ct.entries().get(0);
        assertEquals(ClassTweaker.Directive.EXTEND_ENUM, e.directive());

        ClassTweaker.EnumExtensionTarget t = (ClassTweaker.EnumExtensionTarget) e.target();
        assertEquals("net/minecraft/world/inventory/RecipeBookType", t.targetEnum());
        assertEquals("EXAMPLE_MOD_RECIPE_BOOK_TYPE", t.constantName());
    }

    @Test
    void parsesTransitivePrefixAcrossAllDirectives() {
        String src = """
                classTweaker v1 official
                transitive-accessible class net/example/Foo
                transitive-extendable class net/example/Bar
                transitive-mutable field net/example/Foo bar I
                transitive-inject-interface net/example/Foo com/example/MyInterface
                transitive-extend-enum net/example/MyEnum CONST
                """;
        ClassTweaker ct = ClassTweakerParser.parse(src);
        assertEquals(5, ct.entries().size());
        for (ClassTweaker.Entry e : ct.entries()) {
            assertTrue(e.transitive(), "Entry should be transitive: " + e);
        }
    }

    @Test
    void namespaceMustBeOfficial() {
        // SPEC §5.17.1: Class Tweakers convention is `official`.
        String src = "classTweaker v1 named\n";
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ClassTweakerParser.parse(src));
        assertTrue(ex.getMessage().contains("official"),
                "Error mentions the required namespace: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("named"),
                "Error mentions the offending namespace: " + ex.getMessage());
    }

    @Test
    void emptyOrAllCommentFilesFailWithHeaderHint() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ClassTweakerParser.parse("# only a comment\n\n"));
        assertTrue(ex.getMessage().contains("classTweaker v1 official"),
                "Empty-file error names the expected header: " + ex.getMessage());
    }

    @Test
    void trailingHashIsComment() {
        String src = """
                classTweaker v1 official
                accessible class net/example/Foo  # widens vanilla Screen
                """;
        ClassTweaker ct = ClassTweakerParser.parse(src);
        assertEquals(1, ct.entries().size());
        ClassTweaker.ClassTarget t = (ClassTweaker.ClassTarget) ct.entries().get(0).target();
        assertEquals("net/example/Foo", t.name());
    }

    @Test
    void leadingHashSkipsLine() {
        String src = """
                classTweaker v1 official
                # one
                #two without space
                accessible class net/example/Foo
                """;
        ClassTweaker ct = ClassTweakerParser.parse(src);
        assertEquals(1, ct.entries().size());
    }

    @Test
    void emptyLinesPermittedAnywhere() {
        String src = """

                classTweaker v1 official

                accessible class net/example/Foo

                """;
        ClassTweaker ct = ClassTweakerParser.parse(src);
        assertEquals(1, ct.entries().size());
    }

    @Test
    void extraWhitespaceTokenizedAsSingleSeparator() {
        String src = "classTweaker v1 official\naccessible   class\tnet/example/Foo\n";
        ClassTweaker ct = ClassTweakerParser.parse(src);
        assertEquals("net/example/Foo",
                ((ClassTweaker.ClassTarget) ct.entries().get(0).target()).name());
    }

    @Test
    void unknownDirectiveFailsWithSuggestion() {
        String src = """
                classTweaker v1 official
                publicize class net/example/Foo
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ClassTweakerParser.parse(src));
        assertTrue(ex.getMessage().contains("accessible"));
        assertTrue(ex.getMessage().contains("inject-interface"));
        assertTrue(ex.getMessage().contains("publicize"));
    }

    @Test
    void unknownTargetKindFailsWithSuggestion() {
        String src = """
                classTweaker v1 official
                accessible widget net/example/Foo
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ClassTweakerParser.parse(src));
        assertTrue(ex.getMessage().contains("widget"),
                "Error includes the offending kind: " + ex.getMessage());
    }

    @Test
    void wrongTokenCountForClassDirectiveFails() {
        String src = """
                classTweaker v1 official
                accessible class net/example/Foo extra
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ClassTweakerParser.parse(src));
        assertTrue(ex.getMessage().contains("class directive"));
    }

    @Test
    void wrongTokenCountForInjectInterfaceFails() {
        String src = """
                classTweaker v1 official
                inject-interface net/example/Foo
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ClassTweakerParser.parse(src));
        assertTrue(ex.getMessage().contains("inject-interface"));
    }

    @Test
    void wrongTokenCountForExtendEnumFails() {
        String src = """
                classTweaker v1 official
                extend-enum net/example/MyEnum CONST EXTRA_TOKEN
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ClassTweakerParser.parse(src));
        assertTrue(ex.getMessage().contains("extend-enum"));
        assertTrue(ex.getMessage().contains("constructor arguments"),
                "Error mentions v1 doesn't support constructor args: " + ex.getMessage());
    }

    @Test
    void mutableOnClassRejected() {
        String src = """
                classTweaker v1 official
                mutable class net/example/Foo
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ClassTweakerParser.parse(src));
        assertTrue(ex.getMessage().contains("mutable"));
        assertTrue(ex.getMessage().contains("field"),
                "Error explains mutable is field-only: " + ex.getMessage());
    }

    @Test
    void extendableOnFieldRejected() {
        String src = """
                classTweaker v1 official
                extendable field net/example/Foo bar I
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ClassTweakerParser.parse(src));
        assertTrue(ex.getMessage().contains("extendable"));
        assertTrue(ex.getMessage().contains("Line 2"),
                "Combination error carries line number: " + ex.getMessage());
    }

    @Test
    void unsupportedVersionRejected() {
        String src = "classTweaker v2 official\n";
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ClassTweakerParser.parse(src));
        assertTrue(ex.getMessage().contains("v2"));
    }

    @Test
    void malformedHeaderRejected() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ClassTweakerParser.parse("classTweaker official v1\n"));
        assertTrue(ex.getMessage().contains("v1"),
                "Error names the expected header shape: " + ex.getMessage());
    }
}
