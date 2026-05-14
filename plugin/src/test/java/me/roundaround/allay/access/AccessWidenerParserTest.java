package me.roundaround.allay.access;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccessWidenerParserTest {

    @Test
    void parsesV2HeaderAndAllThreeTargetKinds() {
        String src = """
                accessWidener v2 named
                accessible class net/example/Foo
                accessible field net/example/Foo bar I
                accessible method net/example/Foo tick ()V
                """;
        AccessWidener aw = AccessWidenerParser.parse(src);
        assertEquals(2, aw.version());
        assertEquals("named", aw.namespace());
        assertEquals(3, aw.entries().size());

        AccessWidener.Entry cls = aw.entries().get(0);
        assertEquals(AccessWidener.Access.ACCESSIBLE, cls.access());
        assertFalse(cls.transitive());
        assertEquals(new AccessWidener.ClassTarget("net/example/Foo"), cls.target());

        AccessWidener.Entry fld = aw.entries().get(1);
        assertEquals(new AccessWidener.FieldTarget("net/example/Foo", "bar", "I"), fld.target());

        AccessWidener.Entry mth = aw.entries().get(2);
        assertEquals(new AccessWidener.MethodTarget("net/example/Foo", "tick", "()V"), mth.target());
    }

    @Test
    void parsesV1HeaderAndRestrictsToV1Features() {
        String src = """
                accessWidener v1 named
                accessible class net/example/Foo
                extendable class net/example/Foo
                """;
        AccessWidener aw = AccessWidenerParser.parse(src);
        assertEquals(1, aw.version());
        assertEquals(2, aw.entries().size());
    }

    @Test
    void v1RejectsMutableDirective() {
        // `mutable` was added in v2.
        String src = """
                accessWidener v1 named
                mutable field net/example/Foo bar I
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidenerParser.parse(src));
        assertTrue(ex.getMessage().contains("v2-only"),
                "Error mentions v2-only: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("Line 2"),
                "Error has 1-based line number: " + ex.getMessage());
    }

    @Test
    void v1RejectsTransitivePrefix() {
        String src = """
                accessWidener v1 named
                transitive-accessible class net/example/Foo
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidenerParser.parse(src));
        assertTrue(ex.getMessage().contains("v2-only"));
        assertTrue(ex.getMessage().contains("transitive-"));
    }

    @Test
    void v2AcceptsTransitivePrefixAcrossAllAccessKeywords() {
        String src = """
                accessWidener v2 named
                transitive-accessible class net/example/Foo
                transitive-extendable class net/example/Bar
                transitive-mutable field net/example/Foo bar I
                """;
        AccessWidener aw = AccessWidenerParser.parse(src);
        assertEquals(3, aw.entries().size());
        for (AccessWidener.Entry e : aw.entries()) {
            assertTrue(e.transitive(), "Entry should be transitive: " + e);
        }
    }

    @Test
    void namespaceMustBeNamed() {
        // SPEC §1.2: no remap step → only `named` is valid.
        String src = "accessWidener v2 intermediary\n";
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidenerParser.parse(src));
        assertTrue(ex.getMessage().contains("named"),
                "Error mentions the required namespace: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("intermediary"),
                "Error mentions the offending namespace: " + ex.getMessage());
    }

    @Test
    void emptyOrAllCommentFilesFailWithHeaderHint() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidenerParser.parse("# only a comment\n\n"));
        assertTrue(ex.getMessage().contains("accessWidener v"),
                "Empty-file error names the expected header: " + ex.getMessage());
    }

    @Test
    void trailingHashIsComment() {
        String src = """
                accessWidener v2 named
                accessible class net/example/Foo  # widens vanilla Screen
                """;
        AccessWidener aw = AccessWidenerParser.parse(src);
        assertEquals(1, aw.entries().size());
        AccessWidener.ClassTarget t = (AccessWidener.ClassTarget) aw.entries().get(0).target();
        assertEquals("net/example/Foo", t.name(),
                "Trailing comment stripped before tokenization");
    }

    @Test
    void leadingHashSkipsLine() {
        String src = """
                accessWidener v2 named
                # one
                #two without space
                accessible class net/example/Foo
                """;
        AccessWidener aw = AccessWidenerParser.parse(src);
        assertEquals(1, aw.entries().size());
    }

    @Test
    void emptyLinesPermittedAnywhere() {
        String src = """

                accessWidener v2 named

                accessible class net/example/Foo

                """;
        AccessWidener aw = AccessWidenerParser.parse(src);
        assertEquals(1, aw.entries().size());
    }

    @Test
    void extraWhitespaceTokenizedAsSingleSeparator() {
        String src = "accessWidener v2 named\naccessible   class\tnet/example/Foo\n";
        AccessWidener aw = AccessWidenerParser.parse(src);
        assertEquals("net/example/Foo",
                ((AccessWidener.ClassTarget) aw.entries().get(0).target()).name());
    }

    @Test
    void unknownDirectiveFailsWithSuggestion() {
        String src = """
                accessWidener v2 named
                publicize class net/example/Foo
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidenerParser.parse(src));
        assertTrue(ex.getMessage().contains("accessible"));
        assertTrue(ex.getMessage().contains("publicize"));
    }

    @Test
    void unknownTargetKindFailsWithSuggestion() {
        String src = """
                accessWidener v2 named
                accessible widget net/example/Foo
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidenerParser.parse(src));
        assertTrue(ex.getMessage().contains("widget"),
                "Error includes the offending kind: " + ex.getMessage());
    }

    @Test
    void wrongTokenCountForClassFails() {
        String src = """
                accessWidener v2 named
                accessible class net/example/Foo extra
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidenerParser.parse(src));
        assertTrue(ex.getMessage().contains("class directive"));
    }

    @Test
    void wrongTokenCountForFieldFails() {
        String src = """
                accessWidener v2 named
                accessible field net/example/Foo bar
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidenerParser.parse(src));
        assertTrue(ex.getMessage().contains("field directive"));
    }

    @Test
    void mutableOnClassRejected() {
        String src = """
                accessWidener v2 named
                mutable class net/example/Foo
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidenerParser.parse(src));
        assertTrue(ex.getMessage().contains("mutable"));
        assertTrue(ex.getMessage().contains("field"),
                "Error explains mutable is field-only: " + ex.getMessage());
    }

    @Test
    void extendableOnFieldRejected() {
        String src = """
                accessWidener v2 named
                extendable field net/example/Foo bar I
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidenerParser.parse(src));
        assertTrue(ex.getMessage().contains("extendable"));
        // Combination error originates from the model; parser prepends a line number.
        assertTrue(ex.getMessage().contains("Line 2"),
                "Combination error carries line number: " + ex.getMessage());
    }

    @Test
    void unsupportedVersionRejected() {
        String src = "accessWidener v3 named\n";
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidenerParser.parse(src));
        assertTrue(ex.getMessage().contains("v3"));
    }

    @Test
    void malformedHeaderRejected() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AccessWidenerParser.parse("accessWidener named v2\n"));
        assertTrue(ex.getMessage().contains("v<1|2>"),
                "Error names the expected header shape: " + ex.getMessage());
    }
}
