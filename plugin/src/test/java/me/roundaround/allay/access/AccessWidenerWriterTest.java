package me.roundaround.allay.access;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AccessWidenerWriterTest {

    @Test
    void headerEmittedWithVersionAndNamespace() {
        String aw = AccessWidenerWriter.write(new AccessWidener(2, "named", List.of()));
        assertEquals("accessWidener v2 named\n", aw);
    }

    @Test
    void v1HeaderEmittedAlongsideV1Features() {
        String aw = AccessWidenerWriter.write(new AccessWidener(1, "named", List.of(
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.ClassTarget("net/example/Foo")))));
        assertEquals("""
                accessWidener v1 named
                accessible class net/example/Foo
                """, aw);
    }

    @Test
    void allDirectiveAndTargetCombinationsRenderCorrectly() {
        AccessWidener aw = new AccessWidener(2, "named", List.of(
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.ClassTarget("net/example/Foo")),
                new AccessWidener.Entry(AccessWidener.Access.EXTENDABLE, false,
                        new AccessWidener.ClassTarget("net/example/Bar")),
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.FieldTarget("net/example/Foo", "bar", "I")),
                new AccessWidener.Entry(AccessWidener.Access.MUTABLE, false,
                        new AccessWidener.FieldTarget("net/example/Foo", "baz", "Z")),
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.MethodTarget("net/example/Foo", "tick", "()V")),
                new AccessWidener.Entry(AccessWidener.Access.EXTENDABLE, false,
                        new AccessWidener.MethodTarget("net/example/Foo", "init", "()V"))));
        assertEquals("""
                accessWidener v2 named
                accessible class net/example/Foo
                extendable class net/example/Bar
                accessible field net/example/Foo bar I
                mutable field net/example/Foo baz Z
                accessible method net/example/Foo tick ()V
                extendable method net/example/Foo init ()V
                """, AccessWidenerWriter.write(aw));
    }

    @Test
    void transitivePrefixEmittedOnV2Entries() {
        AccessWidener aw = new AccessWidener(2, "named", List.of(
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, true,
                        new AccessWidener.ClassTarget("net/example/Foo"))));
        assertEquals("""
                accessWidener v2 named
                transitive-accessible class net/example/Foo
                """, AccessWidenerWriter.write(aw));
    }

    @Test
    void transitiveEntryOnV1WidenerIsProgrammingError() {
        // The parser rejects transitive- on v1 input; emission of a v1
        // widener that somehow contains a transitive entry is a
        // programming error in the merge path.
        AccessWidener malformed = new AccessWidener(1, "named", List.of(
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, true,
                        new AccessWidener.ClassTarget("net/example/Foo"))));
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> AccessWidenerWriter.write(malformed));
        assertEquals(true, ex.getMessage().contains("transitive"));
        assertEquals(true, ex.getMessage().contains("v1"));
    }

    @Test
    void identicalAwLinesDeduped() {
        AccessWidener aw = new AccessWidener(2, "named", List.of(
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.ClassTarget("net/example/Foo")),
                new AccessWidener.Entry(AccessWidener.Access.ACCESSIBLE, false,
                        new AccessWidener.ClassTarget("net/example/Foo"))));
        assertEquals("""
                accessWidener v2 named
                accessible class net/example/Foo
                """, AccessWidenerWriter.write(aw));
    }

    @Test
    void roundtripPreservesAllDirectiveShapes() {
        // parse → write → parse must yield an equal model (modulo entry
        // dedup). Acts as a fuzz check across the full directive
        // surface; catches parser/writer asymmetry.
        String src = """
                accessWidener v2 named
                accessible class net/example/Foo
                extendable class net/example/Bar
                accessible field net/example/Foo bar I
                mutable field net/example/Foo baz Z
                accessible method net/example/Foo tick ()V
                extendable method net/example/Foo init ()V
                transitive-accessible class net/example/Baz
                """;
        AccessWidener firstParse = AccessWidenerParser.parse(src);
        String rendered = AccessWidenerWriter.write(firstParse);
        AccessWidener secondParse = AccessWidenerParser.parse(rendered);
        assertEquals(firstParse.version(), secondParse.version());
        assertEquals(firstParse.namespace(), secondParse.namespace());
        assertEquals(firstParse.entries(), secondParse.entries());
    }
}
