package me.roundaround.allay.variants;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Rewrites the {@code Constants.class} bytecode in a variant JAR so the
 * {@code ACTIVE_VARIANT} field's static initializer loads the correct
 * {@code Variant} enum constant for the variant being produced
 * (SPEC §5.10).
 *
 * <p>Matching rule (per spec): the {@code <clinit>} method's
 * {@code GETSTATIC} instruction whose owner internal name ends with
 * {@code "Variant"} AND whose descriptor ends with {@code "Variant;"}.
 * Swaps {@code field.name} to the new variant constant. Other
 * instructions and methods are left untouched.
 *
 * <p>Caller responsibility (handled by {@link VariantJarsTask}): when
 * {@code Constants.class} isn't present in the JAR (tree-shaking, library
 * mode, etc.), warn but don't fail. This rewriter just operates on bytes
 * it's given.
 */
public final class ConstantsClassRewriter {

    private ConstantsClassRewriter() {
    }

    public static byte[] rewrite(byte[] classBytes, String newVariantConstantName) {
        ClassReader reader = new ClassReader(classBytes);
        ClassNode classNode = new ClassNode();
        reader.accept(classNode, 0);

        for (MethodNode method : classNode.methods) {
            if (!"<clinit>".equals(method.name)) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions) {
                if (insn.getOpcode() != Opcodes.GETSTATIC) {
                    continue;
                }
                FieldInsnNode field = (FieldInsnNode) insn;
                // owner is the JVM internal name (slash-separated). The Variant enum
                // class lives at {package}/Variant; descriptor is L{package}/Variant;.
                if (field.owner.endsWith("Variant") && field.desc.endsWith("Variant;")) {
                    field.name = newVariantConstantName;
                }
            }
        }

        ClassWriter writer = new ClassWriter(0);
        classNode.accept(writer);
        return writer.toByteArray();
    }
}
