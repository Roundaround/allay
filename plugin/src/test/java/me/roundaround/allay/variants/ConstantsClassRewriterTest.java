package me.roundaround.allay.variants;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConstantsClassRewriterTest {

    @Test
    void rewriteSwapsVariantConstantNameInClinitGetstatic() {
        byte[] original = synthesizeConstantsClass(
                "com/example/testmod/generated", "BASE");
        byte[] rewritten = ConstantsClassRewriter.rewrite(original, "ALPHA");

        // Walk <clinit> in the rewritten class and verify the GETSTATIC field name flipped.
        List<String> getstaticFieldNames = collectClinitGetstaticNames(rewritten);
        assertEquals(List.of("ALPHA"), getstaticFieldNames,
                "GETSTATIC on the Variant class should now load .ALPHA instead of .BASE");
    }

    @Test
    void rewriteLeavesUnrelatedGetstaticInstructionsAlone() {
        // Synthesize a class whose <clinit> reads BOTH a Variant field AND an
        // unrelated System.out field. The rewriter should only touch the Variant one.
        byte[] original = synthesizeMultiGetstaticClass(
                "com/example/testmod/generated", "BASE");
        byte[] rewritten = ConstantsClassRewriter.rewrite(original, "ALPHA");

        List<String> getstaticOwners = new ArrayList<>();
        new ClassReader(rewritten).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                if (!"<clinit>".equals(name)) return null;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitFieldInsn(int opcode, String owner, String fieldName, String desc) {
                        if (opcode == Opcodes.GETSTATIC) {
                            getstaticOwners.add(owner + "." + fieldName);
                        }
                    }
                };
            }
        }, 0);

        assertTrue(getstaticOwners.contains("com/example/testmod/generated/Variant.ALPHA"),
                "Variant GETSTATIC was rewritten to ALPHA: " + getstaticOwners);
        assertTrue(getstaticOwners.contains("java/lang/System.out"),
                "Unrelated System.out GETSTATIC was left alone: " + getstaticOwners);
    }

    @Test
    void rewriteIsIdempotentWhenAppliedTwice() {
        byte[] original = synthesizeConstantsClass(
                "com/example/testmod/generated", "BASE");
        byte[] once = ConstantsClassRewriter.rewrite(original, "ALPHA");
        byte[] twice = ConstantsClassRewriter.rewrite(once, "ALPHA");
        assertEquals(List.of("ALPHA"), collectClinitGetstaticNames(twice),
                "Re-running with the same target is a no-op (still ALPHA)");
    }

    /**
     * Build a Constants-style class with a single GETSTATIC in {@code <clinit>}
     * loading the named Variant enum constant into ACTIVE_VARIANT.
     */
    private static byte[] synthesizeConstantsClass(String variantPackageInternal, String initialConstant) {
        String variantClass = variantPackageInternal + "/Variant";
        String constantsClass = variantPackageInternal + "/Constants";
        String variantDesc = "L" + variantClass + ";";

        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
                constantsClass, null, "java/lang/Object", null);

        FieldVisitor fv = cw.visitField(
                Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
                "ACTIVE_VARIANT", variantDesc, null, null);
        fv.visitEnd();

        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        mv.visitCode();
        mv.visitFieldInsn(Opcodes.GETSTATIC, variantClass, initialConstant, variantDesc);
        mv.visitFieldInsn(Opcodes.PUTSTATIC, constantsClass, "ACTIVE_VARIANT", variantDesc);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(1, 0);
        mv.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    /** Like {@link #synthesizeConstantsClass} but with an extra unrelated GETSTATIC. */
    private static byte[] synthesizeMultiGetstaticClass(String variantPackageInternal, String initialConstant) {
        String variantClass = variantPackageInternal + "/Variant";
        String constantsClass = variantPackageInternal + "/Constants";
        String variantDesc = "L" + variantClass + ";";

        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
                constantsClass, null, "java/lang/Object", null);

        cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
                "ACTIVE_VARIANT", variantDesc, null, null).visitEnd();

        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        mv.visitCode();
        // Unrelated GETSTATIC — used as a marker we shouldn't touch.
        mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;");
        mv.visitInsn(Opcodes.POP);
        // The Variant field — this one should be rewritten.
        mv.visitFieldInsn(Opcodes.GETSTATIC, variantClass, initialConstant, variantDesc);
        mv.visitFieldInsn(Opcodes.PUTSTATIC, constantsClass, "ACTIVE_VARIANT", variantDesc);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(2, 0);
        mv.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    private static List<String> collectClinitGetstaticNames(byte[] classBytes) {
        List<String> names = new ArrayList<>();
        new ClassReader(classBytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                if (!"<clinit>".equals(name)) return null;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitFieldInsn(int opcode, String owner, String fieldName, String desc) {
                        if (opcode == Opcodes.GETSTATIC && owner.endsWith("Variant")) {
                            names.add(fieldName);
                        }
                    }
                };
            }
        }, 0);
        return names;
    }
}
