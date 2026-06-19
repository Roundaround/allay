package me.roundaround.allay.annotations;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Builders for synthetic {@code .class} bytecode used in scanner tests.
 * Avoids needing real Java compilation by emitting just enough bytes for
 * ASM to parse — bodies are empty, signatures are minimal.
 */
final class TestClassFactory {

    private TestClassFactory() {
    }

    /** A class with {@code @Entrypoint(value)} on the type. */
    static byte[] classWithTypeEntrypoint(String fqn, String entrypointType) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internal(fqn), null, "java/lang/Object", null);
        AnnotationVisitor av = cw.visitAnnotation(AnnotationDescriptors.ENTRYPOINT, false);
        av.visit("value", entrypointType);
        av.visitEnd();
        defaultCtor(cw);
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** A class with a method annotated {@code @Entrypoint(value)}. */
    static byte[] classWithMethodEntrypoint(String fqn, String methodName, String entrypointType) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internal(fqn), null, "java/lang/Object", null);
        defaultCtor(cw);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                methodName, "()V", null, null);
        AnnotationVisitor av = mv.visitAnnotation(AnnotationDescriptors.ENTRYPOINT, false);
        av.visit("value", entrypointType);
        av.visitEnd();
        mv.visitCode();
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** A class with a field annotated {@code @Entrypoint(value)}. */
    static byte[] classWithFieldEntrypoint(String fqn, String fieldName, String entrypointType) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internal(fqn), null, "java/lang/Object", null);
        defaultCtor(cw);
        FieldVisitor fv = cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
                fieldName, "Ljava/lang/Object;", null, null);
        AnnotationVisitor av = fv.visitAnnotation(AnnotationDescriptors.ENTRYPOINT, false);
        av.visit("value", entrypointType);
        av.visitEnd();
        fv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** A SpongePowered-style {@code @Mixin(value = {classes...})} class. */
    static byte[] mixinClass(String mixinFqn, String... targetFqns) {
        return mixinClass(mixinFqn, new String[0], false, null, targetFqns);
    }

    /** A mixin with both class targets and string targets. */
    static byte[] mixinClassWithStringTargets(String mixinFqn, String[] classTargets, String[] stringTargets) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
                internal(mixinFqn), null, "java/lang/Object", new String[0]);
        AnnotationVisitor mixin = cw.visitAnnotation(AnnotationDescriptors.MIXIN, false);
        if (classTargets.length > 0) {
            AnnotationVisitor arr = mixin.visitArray("value");
            for (String target : classTargets) {
                arr.visit(null, Type.getObjectType(internal(target)));
            }
            arr.visitEnd();
        }
        if (stringTargets.length > 0) {
            AnnotationVisitor arr = mixin.visitArray("targets");
            for (String target : stringTargets) {
                arr.visit(null, target);
            }
            arr.visitEnd();
        }
        mixin.visitEnd();
        defaultCtor(cw);
        cw.visitEnd();
        return cw.toByteArray();
    }

    /**
     * A mixin class with optional {@code @MixinEnv(env)} override and
     * optional implements clause.
     */
    static byte[] mixinClass(String mixinFqn, String[] interfaceFqns, boolean withMixinEnv,
                             String mixinEnvValue, String... targetFqns) {
        ClassWriter cw = new ClassWriter(0);
        String[] internalInterfaces = new String[interfaceFqns.length];
        for (int i = 0; i < interfaceFqns.length; i++) {
            internalInterfaces[i] = internal(interfaceFqns[i]);
        }
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
                internal(mixinFqn), null, "java/lang/Object", internalInterfaces);

        AnnotationVisitor mixin = cw.visitAnnotation(AnnotationDescriptors.MIXIN, false);
        AnnotationVisitor arr = mixin.visitArray("value");
        for (String target : targetFqns) {
            arr.visit(null, Type.getObjectType(internal(target)));
        }
        arr.visitEnd();
        mixin.visitEnd();

        if (withMixinEnv) {
            AnnotationVisitor env = cw.visitAnnotation(AnnotationDescriptors.MIXIN_ENV, false);
            env.visitEnum("value", "L" + AnnotationDescriptors.MIXIN_ENV_ENUM_INTERNAL + ";", mixinEnvValue);
            env.visitEnd();
        }

        defaultCtor(cw);
        cw.visitEnd();
        return cw.toByteArray();
    }

    /**
     * A class annotated with NeoForge's {@code @Mod(modId)}. The scanner
     * folds these into the {@code main} entrypoint bucket and exposes
     * them under {@link ScanResult#modAnnotations()} for the FML patcher's
     * validation pass.
     */
    static byte[] classWithNeoForgeMod(String fqn, String modId) {
        return classWithMod(fqn, modId, AnnotationDescriptors.NEOFORGE_MOD);
    }

    /** A class annotated with Forge's {@code @Mod(modId)}. */
    static byte[] classWithForgeMod(String fqn, String modId) {
        return classWithMod(fqn, modId, AnnotationDescriptors.FORGE_MOD);
    }

    private static byte[] classWithMod(String fqn, String modId, String descriptor) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internal(fqn), null, "java/lang/Object", null);
        AnnotationVisitor av = cw.visitAnnotation(descriptor, true);
        av.visit("value", modId);
        av.visitEnd();
        defaultCtor(cw);
        cw.visitEnd();
        return cw.toByteArray();
    }

    /**
     * A class that carries both {@code @Entrypoint(MAIN)} and NeoForge's
     * {@code @Mod(modId)} on the same type. Exists so the scanner test
     * can verify the {@code @Mod}-fold doesn't double-count when a
     * consumer writes both annotations.
     */
    static byte[] classWithBothMainEntrypointAndNeoForgeMod(String fqn, String modId) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internal(fqn), null, "java/lang/Object", null);
        AnnotationVisitor entrypoint = cw.visitAnnotation(AnnotationDescriptors.ENTRYPOINT, false);
        entrypoint.visit("value", "main");
        entrypoint.visitEnd();
        AnnotationVisitor mod = cw.visitAnnotation(AnnotationDescriptors.NEOFORGE_MOD, true);
        mod.visit("value", modId);
        mod.visitEnd();
        defaultCtor(cw);
        cw.visitEnd();
        return cw.toByteArray();
    }

    /**
     * A class annotated with Fabric's {@code @Environment(EnvType.value)}. Used
     * by the game-class env scanner tests to synthesize a stripped
     * Mojang class without needing a real Fabric-built JAR.
     */
    static byte[] classWithFabricEnvironment(String fqn, String envValue) {
        return classWithEnvAnnotation(fqn,
                AnnotationDescriptors.FABRIC_ENVIRONMENT,
                AnnotationDescriptors.FABRIC_ENV_TYPE_ENUM_INTERNAL,
                envValue);
    }

    /** A class annotated with NeoForge's {@code @OnlyIn(Dist.value)}. */
    static byte[] classWithNeoForgeOnlyIn(String fqn, String distValue) {
        return classWithEnvAnnotation(fqn,
                AnnotationDescriptors.NEOFORGE_ONLY_IN,
                AnnotationDescriptors.NEOFORGE_DIST_ENUM_INTERNAL,
                distValue);
    }

    /** A class annotated with Forge's {@code @OnlyIn(Dist.value)}. */
    static byte[] classWithForgeOnlyIn(String fqn, String distValue) {
        return classWithEnvAnnotation(fqn,
                AnnotationDescriptors.FORGE_ONLY_IN,
                AnnotationDescriptors.FORGE_DIST_ENUM_INTERNAL,
                distValue);
    }

    private static byte[] classWithEnvAnnotation(
            String fqn, String descriptor, String enumInternal, String enumValue) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internal(fqn), null, "java/lang/Object", null);
        AnnotationVisitor ann = cw.visitAnnotation(descriptor, true);
        ann.visitEnum("value", "L" + enumInternal + ";", enumValue);
        ann.visitEnd();
        defaultCtor(cw);
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** An interface annotated {@code @InjectedInterface}. */
    static byte[] injectedInterface(String interfaceFqn) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17,
                Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                internal(interfaceFqn), null, "java/lang/Object", null);
        AnnotationVisitor ann = cw.visitAnnotation(AnnotationDescriptors.INJECTED_INTERFACE, false);
        ann.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    static byte[] dataGenClass(String fqn) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internal(fqn), null, "java/lang/Object", null);
        AnnotationVisitor ann = cw.visitAnnotation(AnnotationDescriptors.DATAGEN, false);
        ann.visitEnd();
        defaultCtor(cw);
        cw.visitEnd();
        return cw.toByteArray();
    }

    /**
     * A game-test class carrying {@code @ClientGameTest} (when {@code client})
     * or {@code @ServerGameTest}, plus the optional {@code @Only} / {@code @Disabled}
     * focus/skip markers. Mirrors a real consumer test holder closely enough for
     * the scanner to record it in the right list(s).
     */
    static byte[] gameTestClass(String fqn, boolean client, boolean only, boolean disabled) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internal(fqn), null, "java/lang/Object", null);
        cw.visitAnnotation(client
                ? AnnotationDescriptors.CLIENT_GAME_TEST
                : AnnotationDescriptors.SERVER_GAME_TEST, false).visitEnd();
        if (only) {
            cw.visitAnnotation(AnnotationDescriptors.ONLY, false).visitEnd();
        }
        if (disabled) {
            cw.visitAnnotation(AnnotationDescriptors.DISABLED, false).visitEnd();
        }
        defaultCtor(cw);
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** A class carrying {@code @IntegrationGameTest} (the two-process integration marker). */
    static byte[] integrationGameTestClass(String fqn) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internal(fqn), null, "java/lang/Object", null);
        cw.visitAnnotation(AnnotationDescriptors.INTEGRATION_GAME_TEST, false).visitEnd();
        defaultCtor(cw);
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static void defaultCtor(ClassWriter cw) {
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(1, 1);
        mv.visitEnd();
    }

    static String internal(String fqn) {
        return fqn.replace('.', '/');
    }
}
