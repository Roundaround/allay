package me.roundaround.allay.sources;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

/**
 * Rewrites a class file's LineNumberTable from Mojang's original line numbers to
 * the lines of the decompiled source, so a debugger — and the Minecraft Dev
 * plugin's injection-point navigation, which matches bytecode instructions to
 * source expressions by line — land on the right statement. The mapping is what
 * Vineflower dumps per source entry with {@code --dump-code-lines}; same idea as
 * Loom's {@code -linemapped.jar}.
 */
public final class LineNumberRemapper {
    /** Zip extra-field header id Vineflower writes the code-line dump under ("FF"). */
    static final int VINEFLOWER_EXTRA_ID = 0x4646;

    private LineNumberRemapper() {
    }

    /**
     * Decodes Vineflower's {@code --dump-code-lines} zip extra field: a header
     * (id 0x4646, little-endian length), a version byte, then little-endian
     * {@code (bytecodeLine, sourceLine)} short pairs. Returns an empty map when
     * the field is absent or unknown.
     */
    public static Map<Integer, Integer> decodeLineMap(byte[] extra) {
        Map<Integer, Integer> map = new HashMap<>();
        if (extra == null) {
            return map;
        }
        ByteBuffer buf = ByteBuffer.wrap(extra).order(ByteOrder.LITTLE_ENDIAN);
        while (buf.remaining() >= 4) {
            int id = buf.getShort() & 0xFFFF;
            int length = buf.getShort() & 0xFFFF;
            if (length > buf.remaining()) {
                break;
            }
            if (id != VINEFLOWER_EXTRA_ID || length < 1) {
                buf.position(buf.position() + length);
                continue;
            }
            int end = buf.position() + length;
            int version = buf.get() & 0xFF;
            if (version == 1) {
                while (buf.position() + 4 <= end) {
                    int from = buf.getShort() & 0xFFFF;
                    int to = buf.getShort() & 0xFFFF;
                    map.put(from, to);
                }
            }
            buf.position(end);
        }
        return map;
    }

    /**
     * Returns {@code classBytes} with every line-number entry mapped through
     * {@code lineMap}: mapped lines are rewritten, lines past the map's highest
     * original line clamp to its highest destination (Loom's rule for the
     * trailing brace), unmapped lines in between are dropped.
     */
    public static byte[] remap(byte[] classBytes, Map<Integer, Integer> lineMap) {
        if (lineMap.isEmpty()) {
            return classBytes;
        }
        int maxLine = lineMap.keySet().stream().mapToInt(Integer::intValue).max().orElse(0);
        int maxLineDest = lineMap.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        ClassReader reader = new ClassReader(classBytes);
        ClassWriter writer = new ClassWriter(0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(api, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                    @Override
                    public void visitLineNumber(int line, Label start) {
                        if (line <= 0) {
                            super.visitLineNumber(line, start);
                        } else if (line >= maxLine) {
                            super.visitLineNumber(maxLineDest, start);
                        } else {
                            Integer mapped = lineMap.get(line);
                            if (mapped != null) {
                                super.visitLineNumber(mapped, start);
                            }
                        }
                    }
                };
            }
        }, 0);
        return writer.toByteArray();
    }
}
