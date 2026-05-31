package me.roundaround.allay.gamepatch;

import me.roundaround.allay.classtweaker.ClassTweaker;
import me.roundaround.allay.classtweaker.ClassTweakerParser;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for {@link GameJarPatcher}. Each test synthesizes a
 * minimal class with ASM, runs the patcher, and reads the result back
 * with a ClassReader to assert the access flags / interfaces[] came
 * out as expected.
 */
class GameJarPatcherTest {

    @Test
    void noOpPlanReturnsInputByReference() {
        byte[] bytes = makeClass("a/b/Foo", Opcodes.ACC_PUBLIC, null, new String[0]);
        GameJarPatcher.PatchPlan empty = GameJarPatcher.plan(Map.of(), null);

        byte[] out = GameJarPatcher.patch(bytes, empty);

        // No reason to make a copy — the patcher should bail out early
        // and hand back the original buffer.
        assertSame(bytes, out);
    }

    @Test
    void planTargetingDifferentClassPassesThrough() {
        byte[] bytes = makeClass("a/b/Foo", Opcodes.ACC_PUBLIC, null, new String[0]);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(
                Map.of("e/i/IFace", Set.of("a/b/OtherClass")), null);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        // No edit applies to Foo. Pass-through.
        assertSame(bytes, out);
    }

    @Test
    void injectsInterfaceIntoClassWithNoneExisting() {
        byte[] bytes = makeClass("a/b/Foo", Opcodes.ACC_PUBLIC, null, new String[0]);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(
                Map.of("e/i/IFace", Set.of("a/b/Foo")), null);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        assertEquals(List.of("e/i/IFace"), info.interfaces);
    }

    @Test
    void injectsInterfaceAppendedToExistingList() {
        byte[] bytes = makeClass("a/b/Foo", Opcodes.ACC_PUBLIC, null,
                new String[]{"a/b/ExistingIFace"});
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(
                Map.of("e/i/Injected", Set.of("a/b/Foo")), null);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        assertEquals(List.of("a/b/ExistingIFace", "e/i/Injected"), info.interfaces);
    }

    @Test
    void doesNotDuplicateAlreadyInjectedInterface() {
        byte[] bytes = makeClass("a/b/Foo", Opcodes.ACC_PUBLIC, null,
                new String[]{"e/i/Injected"});
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(
                Map.of("e/i/Injected", Set.of("a/b/Foo")), null);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        assertEquals(List.of("e/i/Injected"), info.interfaces);
    }

    @Test
    void accessibleClassWidensPackagePrivateToPublic() {
        byte[] bytes = makeClass("a/b/Foo", 0, null, new String[0]);
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible class a/b/Foo
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(Map.of(), tweaker);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        assertTrue((info.access & Opcodes.ACC_PUBLIC) != 0,
                "ACC_PUBLIC set, access=" + Integer.toHexString(info.access));
        assertEquals(0, info.access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED));
    }

    @Test
    void extendableClassStripsFinal() {
        byte[] bytes = makeClass("a/b/Foo", Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, null, new String[0]);
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                extendable class a/b/Foo
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(Map.of(), tweaker);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        assertEquals(0, info.access & Opcodes.ACC_FINAL);
        assertTrue((info.access & Opcodes.ACC_PUBLIC) != 0);
    }

    @Test
    void accessibleFieldWidensVisibility() {
        byte[] bytes = makeClassWithMembers("a/b/Foo", List.of(
                new Member(true, Opcodes.ACC_PRIVATE, "bar", "I"),
                new Member(true, Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "baz", "I")));
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible field a/b/Foo bar I
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(Map.of(), tweaker);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        Member bar = info.findField("bar");
        Member baz = info.findField("baz");
        assertTrue((bar.access & Opcodes.ACC_PUBLIC) != 0, "bar widened");
        assertEquals(0, bar.access & Opcodes.ACC_PRIVATE);
        // baz unchanged — not targeted.
        assertTrue((baz.access & Opcodes.ACC_PRIVATE) != 0);
    }

    @Test
    void mutableFieldStripsFinal() {
        byte[] bytes = makeClassWithMembers("a/b/Foo", List.of(
                new Member(true, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, "bar", "I")));
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                mutable field a/b/Foo bar I
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(Map.of(), tweaker);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        Member bar = info.findField("bar");
        assertEquals(0, bar.access & Opcodes.ACC_FINAL);
        assertTrue((bar.access & Opcodes.ACC_PUBLIC) != 0,
                "visibility preserved: " + Integer.toHexString(bar.access));
    }

    @Test
    void accessibleMethodWidensVisibility() {
        byte[] bytes = makeClassWithMembers("a/b/Foo", List.of(
                new Member(false, Opcodes.ACC_PRIVATE, "tick", "()V"),
                new Member(false, Opcodes.ACC_PRIVATE, "skip", "()V")));
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible method a/b/Foo tick ()V
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(Map.of(), tweaker);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        Member tick = info.findMethod("tick", "()V");
        Member skip = info.findMethod("skip", "()V");
        assertTrue((tick.access & Opcodes.ACC_PUBLIC) != 0, "tick widened");
        assertEquals(0, tick.access & Opcodes.ACC_PRIVATE);
        assertTrue((skip.access & Opcodes.ACC_PRIVATE) != 0, "skip unchanged");
    }

    @Test
    void methodTweakerRespectsDescriptorOverloads() {
        // Two methods named foo with different descriptors. Only the
        // ()V overload is targeted.
        byte[] bytes = makeClassWithMembers("a/b/Foo", List.of(
                new Member(false, Opcodes.ACC_PRIVATE, "foo", "()V"),
                new Member(false, Opcodes.ACC_PRIVATE, "foo", "(I)V")));
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible method a/b/Foo foo ()V
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(Map.of(), tweaker);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        Member nullary = info.findMethod("foo", "()V");
        Member intArg = info.findMethod("foo", "(I)V");
        assertTrue((nullary.access & Opcodes.ACC_PUBLIC) != 0);
        assertTrue((intArg.access & Opcodes.ACC_PRIVATE) != 0,
                "different descriptor not affected");
    }

    @Test
    void extendableMethodStripsFinal() {
        byte[] bytes = makeClassWithMembers("a/b/Foo", List.of(
                new Member(false, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, "tick", "()V")));
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                extendable method a/b/Foo tick ()V
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(Map.of(), tweaker);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        Member tick = info.findMethod("tick", "()V");
        assertEquals(0, tick.access & Opcodes.ACC_FINAL);
        assertTrue((tick.access & Opcodes.ACC_PUBLIC) != 0);
    }

    @Test
    void injectInterfaceDirectiveAddsInterface() {
        byte[] bytes = makeClass("a/b/Foo", Opcodes.ACC_PUBLIC, null, new String[0]);
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                inject-interface a/b/Foo e/i/Bar
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(Map.of(), tweaker);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        assertEquals(List.of("e/i/Bar"), info.interfaces);
    }

    @Test
    void extendEnumDirectiveIsSilentlySkipped() {
        // The patcher doesn't know how to add an enum constant at the
        // bytecode level — the runtime loader handles it. Patching a
        // class that has only an extend-enum entry should be a no-op
        // on the class header / members.
        byte[] bytes = makeClass("a/b/Color", Opcodes.ACC_PUBLIC | Opcodes.ACC_ENUM, null, new String[0]);
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                extend-enum a/b/Color GREEN
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(Map.of(), tweaker);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        // Class flags unchanged.
        assertEquals(Opcodes.ACC_PUBLIC | Opcodes.ACC_ENUM, info.access);
    }

    @Test
    void combinedEditsApplyTogether() {
        // Real-world scenario: a class gets an injected interface AND
        // an extendable + accessible directive. Verify all three land.
        byte[] bytes = makeClass("a/b/Foo", Opcodes.ACC_FINAL, null, new String[]{"a/b/Existing"});
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible class a/b/Foo
                extendable class a/b/Foo
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(
                Map.of("e/i/Injected", Set.of("a/b/Foo")), tweaker);

        byte[] out = GameJarPatcher.patch(bytes, plan);

        ClassInfo info = ClassInfo.read(out);
        assertTrue((info.access & Opcodes.ACC_PUBLIC) != 0, "widened");
        assertEquals(0, info.access & Opcodes.ACC_FINAL, "de-finaled");
        assertEquals(List.of("a/b/Existing", "e/i/Injected"), info.interfaces);
    }

    @Test
    void patchingIsIdempotent() {
        byte[] bytes = makeClass("a/b/Foo", 0, null, new String[0]);
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible class a/b/Foo
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(
                Map.of("e/i/I", Set.of("a/b/Foo")), tweaker);

        byte[] once = GameJarPatcher.patch(bytes, plan);
        byte[] twice = GameJarPatcher.patch(once, plan);

        assertArrayEquals(once, twice, "patching twice gives identical output");
    }

    @Test
    void accessibleNestedClassWidensInnerClassesEntries() {
        // A protected nested type (e.g. CreativeModeTab.Output) is referenced by simple
        // name in a mixin. javac reads the InnerClasses attribute's member-access flags —
        // present on both the enclosing class and the nested class's own self-entry — to
        // decide reachability, NOT the nested class header. Widening only the header (which
        // is often already public for nested types) leaves javac reporting protected access,
        // so the patcher has to widen the InnerClasses entries too.
        byte[] outer = makeClassWithInnerEntry("a/b/Outer", "a/b/Outer$Inner", "a/b/Outer",
                "Inner", Opcodes.ACC_PROTECTED | Opcodes.ACC_STATIC);
        byte[] inner = makeClassWithInnerEntry("a/b/Outer$Inner", "a/b/Outer$Inner", "a/b/Outer",
                "Inner", Opcodes.ACC_PROTECTED | Opcodes.ACC_STATIC);

        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible class a/b/Outer$Inner
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(Map.of(), tweaker);

        int outerEntry = innerClassAccess(GameJarPatcher.patch(outer, plan), "a/b/Outer$Inner");
        int innerEntry = innerClassAccess(GameJarPatcher.patch(inner, plan), "a/b/Outer$Inner");

        assertTrue((outerEntry & Opcodes.ACC_PUBLIC) != 0, "enclosing InnerClasses entry widened");
        assertEquals(0, outerEntry & Opcodes.ACC_PROTECTED, "enclosing entry no longer protected");
        assertTrue((innerEntry & Opcodes.ACC_PUBLIC) != 0, "nested self InnerClasses entry widened");
        assertEquals(0, innerEntry & Opcodes.ACC_PROTECTED, "nested self entry no longer protected");
        // ACC_STATIC is orthogonal to visibility and must survive.
        assertTrue((outerEntry & Opcodes.ACC_STATIC) != 0, "ACC_STATIC preserved");
    }

    @Test
    void extendableNestedClassStripsFinalOnInnerClassesEntry() {
        byte[] outer = makeClassWithInnerEntry("a/b/Outer", "a/b/Outer$Inner", "a/b/Outer",
                "Inner", Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL);

        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                extendable class a/b/Outer$Inner
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(Map.of(), tweaker);

        int outerEntry = innerClassAccess(GameJarPatcher.patch(outer, plan), "a/b/Outer$Inner");
        assertEquals(0, outerEntry & Opcodes.ACC_FINAL, "final stripped from InnerClasses entry");
        assertTrue((outerEntry & Opcodes.ACC_PUBLIC) != 0, "visibility preserved");
    }

    @Test
    void untargetedInnerClassesEntryPassesThrough() {
        // A class that only happens to reference an unrelated nested type must not have its
        // InnerClasses entry touched.
        byte[] outer = makeClassWithInnerEntry("a/b/Outer", "a/b/Outer$Inner", "a/b/Outer",
                "Inner", Opcodes.ACC_PROTECTED | Opcodes.ACC_STATIC);
        ClassTweaker tweaker = ClassTweakerParser.parse("""
                classTweaker v1 official
                accessible class a/b/Something$Else
                """);
        GameJarPatcher.PatchPlan plan = GameJarPatcher.plan(Map.of(), tweaker);

        byte[] out = GameJarPatcher.patch(outer, plan);
        // a/b/Outer is neither a target nor an enclosing owner of the target — pass-through.
        assertSame(outer, out);
    }

    // ── Bit-level helpers (unit-testing the access flag math directly) ──

    @Test
    void widenToPublicStripsPrivateAndProtected() {
        int access = Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL;
        int result = GameJarPatcher.widenToPublic(access);
        assertTrue((result & Opcodes.ACC_PUBLIC) != 0);
        assertEquals(0, result & Opcodes.ACC_PRIVATE);
        assertEquals(0, result & Opcodes.ACC_PROTECTED);
        // ACC_FINAL preserved — visibility op is orthogonal.
        assertTrue((result & Opcodes.ACC_FINAL) != 0);
    }

    @Test
    void widenToPublicOnAlreadyPublicIsIdempotent() {
        int access = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
        assertEquals(access, GameJarPatcher.widenToPublic(access));
    }

    @Test
    void stripFinalLeavesOtherFlags() {
        int access = Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_STATIC;
        int result = GameJarPatcher.stripFinal(access);
        assertEquals(0, result & Opcodes.ACC_FINAL);
        assertTrue((result & Opcodes.ACC_PUBLIC) != 0);
        assertTrue((result & Opcodes.ACC_STATIC) != 0);
    }

    // ── Synthetic-class helpers ──

    private static byte[] makeClass(String internalName, int access, String superName,
                                    String[] interfaces) {
        ClassWriter w = new ClassWriter(0);
        w.visit(Opcodes.V17, access, internalName,
                /*signature*/ null,
                superName == null ? "java/lang/Object" : superName,
                interfaces);
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] makeClassWithMembers(String internalName, List<Member> members) {
        ClassWriter w = new ClassWriter(0);
        w.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);
        for (Member m : members) {
            if (m.isField) {
                FieldVisitor fv = w.visitField(m.access, m.name, m.desc, null, null);
                fv.visitEnd();
            } else {
                MethodVisitor mv = w.visitMethod(m.access, m.name, m.desc, null, null);
                // Abstract / native methods have no Code attribute; everything else needs one
                // to be JVM-valid. Emit a tiny stub so the resulting class loads cleanly if
                // a future test ever defines it via ClassLoader.
                if ((m.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0) {
                    mv.visitCode();
                    mv.visitInsn(Opcodes.RETURN);
                    mv.visitMaxs(0, 1);
                }
                mv.visitEnd();
            }
        }
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] makeClassWithInnerEntry(String internalName, String innerName,
                                                  String outerName, String simpleName,
                                                  int innerAccess) {
        ClassWriter w = new ClassWriter(0);
        w.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);
        w.visitInnerClass(innerName, outerName, simpleName, innerAccess);
        w.visitEnd();
        return w.toByteArray();
    }

    private static int innerClassAccess(byte[] bytes, String innerInternalName) {
        int[] found = {-1};
        new ClassReader(bytes).accept(new org.objectweb.asm.ClassVisitor(Opcodes.ASM9) {
            @Override
            public void visitInnerClass(String name, String outerName, String innerName, int access) {
                if (name.equals(innerInternalName)) {
                    found[0] = access;
                }
            }
        }, ClassReader.SKIP_CODE);
        if (found[0] == -1) {
            throw new AssertionError("no InnerClasses entry for " + innerInternalName);
        }
        return found[0];
    }

    private record Member(boolean isField, int access, String name, String desc) {
    }

    private record ClassInfo(int access, List<String> interfaces, List<Member> fields,
                             List<Member> methods) {
        static ClassInfo read(byte[] bytes) {
            ClassReader cr = new ClassReader(bytes);
            int access = cr.getAccess();
            String[] ifaces = cr.getInterfaces();
            List<Member> fields = new java.util.ArrayList<>();
            List<Member> methods = new java.util.ArrayList<>();
            cr.accept(new org.objectweb.asm.ClassVisitor(Opcodes.ASM9) {
                @Override public FieldVisitor visitField(int a, String n, String d, String s, Object v) {
                    fields.add(new Member(true, a, n, d));
                    return null;
                }
                @Override public MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
                    methods.add(new Member(false, a, n, d));
                    return null;
                }
            }, ClassReader.SKIP_CODE);
            return new ClassInfo(access, Arrays.asList(ifaces), fields, methods);
        }

        Member findField(String name) {
            for (Member m : fields) {
                if (m.name.equals(name)) return m;
            }
            throw new AssertionError("no field named " + name + " in " + fields);
        }

        Member findMethod(String name, String desc) {
            for (Member m : methods) {
                if (m.name.equals(name) && m.desc.equals(desc)) return m;
            }
            throw new AssertionError("no method " + name + desc + " in " + methods);
        }
    }
}
