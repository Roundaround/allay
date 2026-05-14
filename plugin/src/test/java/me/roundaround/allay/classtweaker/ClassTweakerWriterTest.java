package me.roundaround.allay.classtweaker;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClassTweakerWriterTest {

    @Test
    void headerEmittedWithVersionAndNamespace() {
        String ct = ClassTweakerWriter.write(new ClassTweaker(1, "official", List.of()));
        assertEquals("classTweaker v1 official\n", ct);
    }

    @Test
    void allDirectiveAndTargetCombinationsRenderCorrectly() {
        ClassTweaker ct = new ClassTweaker(1, "official", List.of(
                new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.ClassTarget("net/example/Foo")),
                new ClassTweaker.Entry(ClassTweaker.Directive.EXTENDABLE, false,
                        new ClassTweaker.ClassTarget("net/example/Bar")),
                new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.FieldTarget("net/example/Foo", "bar", "I")),
                new ClassTweaker.Entry(ClassTweaker.Directive.MUTABLE, false,
                        new ClassTweaker.FieldTarget("net/example/Foo", "baz", "Z")),
                new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.MethodTarget("net/example/Foo", "tick", "()V")),
                new ClassTweaker.Entry(ClassTweaker.Directive.EXTENDABLE, false,
                        new ClassTweaker.MethodTarget("net/example/Foo", "init", "()V")),
                new ClassTweaker.Entry(ClassTweaker.Directive.INJECT_INTERFACE, false,
                        new ClassTweaker.InterfaceInjectionTarget(
                                "net/example/Foo", "com/example/MyInterface", "")),
                new ClassTweaker.Entry(ClassTweaker.Directive.EXTEND_ENUM, false,
                        new ClassTweaker.EnumExtensionTarget("net/example/MyEnum", "NEW_CONST"))));
        assertEquals("""
                classTweaker v1 official
                accessible class net/example/Foo
                extendable class net/example/Bar
                accessible field net/example/Foo bar I
                mutable field net/example/Foo baz Z
                accessible method net/example/Foo tick ()V
                extendable method net/example/Foo init ()V
                inject-interface net/example/Foo com/example/MyInterface
                extend-enum net/example/MyEnum NEW_CONST
                """, ClassTweakerWriter.write(ct));
    }

    @Test
    void injectInterfaceEmitsGenericSignatureSuffix() {
        ClassTweaker ct = new ClassTweaker(1, "official", List.of(
                new ClassTweaker.Entry(ClassTweaker.Directive.INJECT_INTERFACE, false,
                        new ClassTweaker.InterfaceInjectionTarget(
                                "net/example/Foo",
                                "com/example/Generic",
                                "<+Ljava/lang/String;>"))));
        assertEquals("""
                classTweaker v1 official
                inject-interface net/example/Foo com/example/Generic<+Ljava/lang/String;>
                """, ClassTweakerWriter.write(ct));
    }

    @Test
    void transitivePrefixEmittedOnAllDirectives() {
        ClassTweaker ct = new ClassTweaker(1, "official", List.of(
                new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, true,
                        new ClassTweaker.ClassTarget("net/example/Foo")),
                new ClassTweaker.Entry(ClassTweaker.Directive.INJECT_INTERFACE, true,
                        new ClassTweaker.InterfaceInjectionTarget(
                                "net/example/Foo", "com/example/MyInterface", "")),
                new ClassTweaker.Entry(ClassTweaker.Directive.EXTEND_ENUM, true,
                        new ClassTweaker.EnumExtensionTarget("net/example/MyEnum", "CONST"))));
        assertEquals("""
                classTweaker v1 official
                transitive-accessible class net/example/Foo
                transitive-inject-interface net/example/Foo com/example/MyInterface
                transitive-extend-enum net/example/MyEnum CONST
                """, ClassTweakerWriter.write(ct));
    }

    @Test
    void identicalLinesDeduped() {
        ClassTweaker ct = new ClassTweaker(1, "official", List.of(
                new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.ClassTarget("net/example/Foo")),
                new ClassTweaker.Entry(ClassTweaker.Directive.ACCESSIBLE, false,
                        new ClassTweaker.ClassTarget("net/example/Foo"))));
        assertEquals("""
                classTweaker v1 official
                accessible class net/example/Foo
                """, ClassTweakerWriter.write(ct));
    }

    @Test
    void roundtripPreservesAllDirectiveShapes() {
        // parse → write → parse must yield an equal model. Catches
        // parser/writer asymmetry across the full directive surface
        // including the new structural directives.
        String src = """
                classTweaker v1 official
                accessible class net/example/Foo
                extendable class net/example/Bar
                accessible field net/example/Foo bar I
                mutable field net/example/Foo baz Z
                accessible method net/example/Foo tick ()V
                extendable method net/example/Foo init ()V
                inject-interface net/example/Foo com/example/MyInterface
                inject-interface net/example/Foo com/example/Generic<+Ljava/lang/String;>
                extend-enum net/example/MyEnum NEW_CONST
                transitive-accessible class net/example/Baz
                transitive-inject-interface net/example/Foo com/example/Another
                """;
        ClassTweaker firstParse = ClassTweakerParser.parse(src);
        String rendered = ClassTweakerWriter.write(firstParse);
        ClassTweaker secondParse = ClassTweakerParser.parse(rendered);
        assertEquals(firstParse.version(), secondParse.version());
        assertEquals(firstParse.namespace(), secondParse.namespace());
        assertEquals(firstParse.entries(), secondParse.entries());
    }
}
