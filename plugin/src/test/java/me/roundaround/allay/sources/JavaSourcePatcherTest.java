package me.roundaround.allay.sources;

import me.roundaround.allay.classtweaker.ClassTweaker;
import me.roundaround.allay.classtweaker.ClassTweakerParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for {@link JavaSourcePatcher} — the regex-based
 * rewriter AL-012 runs on every .java entry of the raw decompiled
 * sources JAR. Each test pins one decompiler-output shape and the
 * expected after-patch transformation.
 */
class JavaSourcePatcherTest {

    @Test
    void injectedInterfaceAddsImplementsAndImport() {
        String source = """
                package net.minecraft.client.gui.components;

                import net.minecraft.client.gui.GuiEventListener;

                public abstract class AbstractWidget extends AbstractContainerEventHandler implements GuiEventListener {
                    public AbstractWidget() {}
                }
                """;
        // plan() takes (interface → targets) — the shape
        // InterfaceInjectionResolver produces.
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(
                Map.of("com/example/foo/LayoutElementExt",
                        Set.of("net/minecraft/client/gui/components/AbstractWidget")),
                null);

        String patched = JavaSourcePatcher.patch(
                "net.minecraft.client.gui.components.AbstractWidget", source, plan);

        assertTrue(patched.contains("import com.example.foo.LayoutElementExt;"),
                "import statement added: " + patched);
        // The implements clause uses the simple name now that the import
        // is present — matches the style of the rest of the implements
        // list and is consistent with how `javac` itself would
        // pretty-print the same declaration.
        assertTrue(patched.contains("implements GuiEventListener, LayoutElementExt"),
                "interface appended to implements list (simple name once imported): " + patched);
    }

    @Test
    void injectedInterfaceUsesSimpleNameWhenAlreadyImported() {
        String source = """
                package net.minecraft.client.gui;

                import com.example.foo.LayoutElementExt;

                public class Foo {
                }
                """;
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(
                Map.of("com.example.foo.LayoutElementExt",
                        Set.of("net/minecraft/client/gui/Foo")),
                null);

        String patched = JavaSourcePatcher.patch("net.minecraft.client.gui.Foo", source, plan);

        assertTrue(patched.contains("implements LayoutElementExt"),
                "simple name used since the import already exists: " + patched);
        long importCount = patched.lines()
                .filter(l -> l.equals("import com.example.foo.LayoutElementExt;")).count();
        assertEquals(1, importCount, "import not duplicated");
    }

    @Test
    void injectedInterfaceIsIdempotent() {
        String source = """
                package n.m;

                import e.X;

                public class C implements X {
                }
                """;
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(
                Map.of("e.X", Set.of("n/m/C")), null);

        String first = JavaSourcePatcher.patch("n.m.C", source, plan);
        String second = JavaSourcePatcher.patch("n.m.C", first, plan);

        assertEquals(first, second, "patching twice produces the same output");
    }

    @Test
    void injectedInterfaceSkipsInterfaceDeclarations() {
        // Interfaces don't `implements` other interfaces (they extend).
        // The runtime injection mechanism also rejects them, so the
        // patcher leaves the source alone rather than emitting invalid Java.
        String source = """
                package n.m;

                public interface SomeInterface {
                    void foo();
                }
                """;
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(
                Map.of("e.X", Set.of("n/m/SomeInterface")), null);

        String patched = JavaSourcePatcher.patch("n.m.SomeInterface", source, plan);

        assertEquals(source, patched);
    }

    @Test
    void accessibleClassPromotesPackagePrivateToPublic() {
        String source = """
                package n.m;

                class Foo {
                }
                """;
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible class n/m/Foo
                """);
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(Map.of(), tweaker);

        String patched = JavaSourcePatcher.patch("n.m.Foo", source, plan);

        assertTrue(patched.contains("public class Foo"), "got: " + patched);
    }

    @Test
    void accessibleClassOnAlreadyPublicIsNoOp() {
        String source = """
                package n.m;

                public class Foo {
                }
                """;
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible class n/m/Foo
                """);
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(Map.of(), tweaker);

        String patched = JavaSourcePatcher.patch("n.m.Foo", source, plan);

        assertEquals(source, patched);
    }

    @Test
    void extendableClassStripsFinalModifier() {
        String source = """
                package n.m;

                public final class Foo {
                }
                """;
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                extendable class n/m/Foo
                """);
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(Map.of(), tweaker);

        String patched = JavaSourcePatcher.patch("n.m.Foo", source, plan);

        assertFalse(patched.contains("final class Foo"));
        assertTrue(patched.contains("public class Foo"));
    }

    @Test
    void accessibleFieldRewritesPrivateToPublic() {
        String source = """
                package n.m;

                public class Foo {
                    private int bar;
                    private final int baz = 0;
                }
                """;
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible field n/m/Foo bar I
                """);
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(Map.of(), tweaker);

        String patched = JavaSourcePatcher.patch("n.m.Foo", source, plan);

        assertTrue(patched.contains("public int bar;"), "bar widened: " + patched);
        assertTrue(patched.contains("private final int baz"), "baz unchanged: " + patched);
    }

    @Test
    void mutableFieldStripsFinal() {
        String source = """
                package n.m;

                public class Foo {
                    private final int bar = 0;
                }
                """;
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                mutable field n/m/Foo bar I
                """);
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(Map.of(), tweaker);

        String patched = JavaSourcePatcher.patch("n.m.Foo", source, plan);

        assertFalse(patched.contains("final int bar"));
        assertTrue(patched.contains("private int bar"), "final stripped, visibility preserved: " + patched);
    }

    @Test
    void accessibleMethodRewritesPrivateToPublic() {
        String source = """
                package n.m;

                public class Foo {
                    private void tick() {}
                    private final void bar() {}
                }
                """;
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible method n/m/Foo tick ()V
                """);
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(Map.of(), tweaker);

        String patched = JavaSourcePatcher.patch("n.m.Foo", source, plan);

        assertTrue(patched.contains("public void tick()"), "tick widened: " + patched);
        assertTrue(patched.contains("private final void bar()"), "bar unchanged: " + patched);
    }

    @Test
    void extendableMethodStripsFinal() {
        String source = """
                package n.m;

                public class Foo {
                    public final void tick() {}
                }
                """;
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                extendable method n/m/Foo tick ()V
                """);
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(Map.of(), tweaker);

        String patched = JavaSourcePatcher.patch("n.m.Foo", source, plan);

        assertFalse(patched.contains("final void tick"));
        assertTrue(patched.contains("public void tick"), "got: " + patched);
    }

    @Test
    void injectInterfaceDirectiveBehavesLikeInjectedInterface() {
        String source = """
                package n.m;

                public class Foo {
                }
                """;
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                inject-interface n/m/Foo e/m/Bar
                """);
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(Map.of(), tweaker);

        String patched = JavaSourcePatcher.patch("n.m.Foo", source, plan);

        assertTrue(patched.contains("import e.m.Bar;"), "import added: " + patched);
        assertTrue(patched.contains("implements Bar"), "implements added: " + patched);
    }

    @Test
    void extendEnumLeavesCommentMarker() {
        String source = """
                package n.m;

                public enum Color {
                    RED,
                    BLUE;
                }
                """;
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                extend-enum n/m/Color GREEN
                """);
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(Map.of(), tweaker);

        String patched = JavaSourcePatcher.patch("n.m.Color", source, plan);

        assertTrue(patched.contains("// Allay: extend-enum adds at runtime: GREEN"),
                "marker comment present: " + patched);
        // Idempotency: re-running the patcher doesn't duplicate the marker.
        String twice = JavaSourcePatcher.patch("n.m.Color", patched, plan);
        long markerCount = twice.lines()
                .filter(l -> l.contains("extend-enum adds at runtime: GREEN")).count();
        assertEquals(1, markerCount);
    }

    @Test
    void edgesForOtherClassesAreIgnored() {
        // The patcher should never touch a source file whose top-level
        // class doesn't match any edit. Vineflower output is one file per
        // top-level class, so this protects against cross-contamination.
        String source = """
                package n.m;

                public class Unrelated {
                    private int x;
                }
                """;
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible field n/m/Foo x I
                """);
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(
                Map.of("e.m.Bar", Set.of("n/m/Foo")), tweaker);

        String patched = JavaSourcePatcher.patch("n.m.Unrelated", source, plan);

        assertEquals(source, patched);
    }

    @Test
    void planIsEmptyWhenBothInputsAreEmpty() {
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(Map.of(), null);
        assertTrue(plan.isEmpty());
        assertEquals(0, plan.targetedClasses().size());
        assertEquals(List.of(), plan.tweakerEntriesFor("anything"));
        assertEquals(Set.of(), plan.injectedInterfacesFor("anything"));
    }

    @Test
    void planMergesBothInputs() {
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible class n/m/Foo
                """);
        JavaSourcePatcher.PatchPlan plan = JavaSourcePatcher.plan(
                Map.of("e.m.Bar", Set.of("n/m/Foo", "n/m/Other")),
                tweaker);

        assertEquals(2, plan.targetedClasses().size());
        assertTrue(plan.targetedClasses().contains("n.m.Foo"));
        assertTrue(plan.targetedClasses().contains("n.m.Other"));
        assertEquals(Set.of("e.m.Bar"), plan.injectedInterfacesFor("n.m.Foo"));
        assertEquals(1, plan.tweakerEntriesFor("n.m.Foo").size());
    }
}
