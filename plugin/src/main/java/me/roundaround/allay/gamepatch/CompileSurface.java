package me.roundaround.allay.gamepatch;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;

/**
 * The part of a class file javac compiles against: the class header and every
 * non-synthetic member's access, name, descriptor, generic signature, checked
 * exceptions and constant value. Code, debug info and annotations are left out,
 * so a recompiled class with the same API compares equal to the original.
 */
final class CompileSurface {
    private CompileSurface() {
    }

    static boolean same(byte[] a, byte[] b) {
        return of(a).equals(of(b));
    }

    static Set<String> of(byte[] classBytes) {
        Set<String> surface = new TreeSet<>();
        new ClassReader(classBytes).accept(new ClassVisitor(Opcodes.ASM9) {
            private String className;

            @Override
            public void visit(int version, int access, String name, String signature,
                              String superName, String[] interfaces) {
                className = name;
                surface.add("class " + access + " " + signature + " " + superName + " "
                        + Arrays.toString(interfaces));
            }

            @Override
            public void visitInnerClass(String name, String outerName, String innerName, int access) {
                // a nested class's real access (private / protected / static) lives only here
                if (name.equals(className)) {
                    surface.add("nested " + access);
                }
            }

            @Override
            public void visitPermittedSubclass(String permittedSubclass) {
                surface.add("permits " + permittedSubclass);
            }

            @Override
            public FieldVisitor visitField(int access, String name, String descriptor,
                                           String signature, Object value) {
                if ((access & Opcodes.ACC_SYNTHETIC) == 0) {
                    surface.add("field " + access + " " + name + " " + descriptor + " " + signature + " " + value);
                }
                return null;
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                if ((access & Opcodes.ACC_SYNTHETIC) == 0) {
                    surface.add("method " + (access & ~Opcodes.ACC_SYNCHRONIZED) + " " + name + descriptor
                            + " " + signature + " " + Arrays.toString(exceptions));
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return surface;
    }
}
