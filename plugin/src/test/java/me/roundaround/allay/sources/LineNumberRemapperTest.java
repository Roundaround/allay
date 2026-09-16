package me.roundaround.allay.sources;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LineNumberRemapperTest {
    @Test
    void decodesVineflowerExtraField() {
        // header id 0x4646 + LE length, version 1, then LE (bytecode, source) short pairs
        ByteBuffer buf = ByteBuffer.allocate(4 + 1 + 8).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 0x4646).putShort((short) 9).put((byte) 1)
                .putShort((short) 396).putShort((short) 367)
                .putShort((short) 397).putShort((short) 368);
        Map<Integer, Integer> map = LineNumberRemapper.decodeLineMap(buf.array());
        assertEquals(Map.of(396, 367, 397, 368), map);
        assertTrue(LineNumberRemapper.decodeLineMap(null).isEmpty());
        assertTrue(LineNumberRemapper.decodeLineMap(new byte[] {1, 2, 3}).isEmpty());
    }

    @Test
    void remapsClampsAndDropsLineNumbers() {
        byte[] original = classWithLines(10, 11, 12, 99);
        byte[] remapped = LineNumberRemapper.remap(original, Map.of(10, 5, 12, 7));
        // 10 -> 5; 11 unmapped and below the max original -> dropped; 12 is the max -> its dest 7; 99 past the map -> clamped to 7
        assertEquals(List.of(5, 7, 7), lineNumbers(remapped));
        assertEquals(List.of(10, 11, 12, 99), lineNumbers(original), "input must stay untouched");
    }

    private static byte[] classWithLines(int... lines) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "T", null, "java/lang/Object", null);
        cw.visitSource("T.java", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "m", "()V", null, null);
        mv.visitCode();
        for (int line : lines) {
            Label l = new Label();
            mv.visitLabel(l);
            mv.visitLineNumber(line, l);
            mv.visitInsn(Opcodes.NOP);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static List<Integer> lineNumbers(byte[] bytes) {
        List<Integer> out = new ArrayList<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitLineNumber(int line, Label start) {
                        out.add(line);
                    }
                };
            }
        }, 0);
        return out;
    }
}
