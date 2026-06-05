package me.roundaround.allay.annotations;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiAnnotationStripperTest {

    @Test
    void stripsMixinEnvButKeepsLoaderMixin() {
        byte[] original = TestClassFactory.mixinClass(
                "com.example.FooMixin", new String[0], true, "CLIENT", "net.minecraft.Foo");

        Set<String> before = annotationsOf(original);
        assertTrue(before.contains(AnnotationDescriptors.MIXIN_ENV));
        assertTrue(before.contains(AnnotationDescriptors.MIXIN));

        byte[] stripped = ApiAnnotationStripper.stripClassBytes(original);
        Set<String> after = annotationsOf(stripped);

        assertFalse(after.contains(AnnotationDescriptors.MIXIN_ENV),
                "@MixinEnv should be stripped");
        assertTrue(after.contains(AnnotationDescriptors.MIXIN),
                "SpongePowered @Mixin must be preserved");
    }

    @Test
    void stripsOrphanedInnerClassRecordAndConstantPoolReference() {
        // @MixinEnv(Env.CLIENT) makes javac emit an InnerClasses record for
        // MixinEnv$Env; dropping the annotation alone leaves that record (and
        // the MixinEnv strings in the constant pool) behind. The strip must
        // remove both so the shipped class has zero trace of the API type.
        byte[] original = TestClassFactory.mixinClass(
                "com.example.FooMixin", new String[0], true, "CLIENT", "net.minecraft.Foo");
        assertTrue(rawContains(original, "me/roundaround/allay/api/MixinEnv"),
                "fixture should reference MixinEnv before stripping");

        byte[] stripped = ApiAnnotationStripper.stripClassBytes(original);
        assertTrue(innerClassesOf(stripped).stream().noneMatch(n -> n.contains("MixinEnv")),
                "orphaned MixinEnv$Env InnerClasses record should be dropped");
        assertFalse(rawContains(stripped, "me/roundaround/allay/api/MixinEnv"),
                "no MixinEnv reference should survive in the constant pool");
    }

    @Test
    void stripsInjectedInterface() {
        byte[] original = TestClassFactory.injectedInterface("com.example.FooExt");
        assertTrue(annotationsOf(original).contains(AnnotationDescriptors.INJECTED_INTERFACE));

        byte[] stripped = ApiAnnotationStripper.stripClassBytes(original);
        assertFalse(annotationsOf(stripped).contains(AnnotationDescriptors.INJECTED_INTERFACE));
    }

    @Test
    void stripsDataGen() {
        byte[] original = TestClassFactory.dataGenClass("com.example.MyDataGen");
        assertTrue(annotationsOf(original).contains(AnnotationDescriptors.DATAGEN));

        byte[] stripped = ApiAnnotationStripper.stripClassBytes(original);
        assertFalse(annotationsOf(stripped).contains(AnnotationDescriptors.DATAGEN),
                "@DataGen should be stripped from the shipped JAR");
    }

    @Test
    void stripsGameTestMarkersIncludingOnlyAndDisabled() {
        // A focused-and-skipped client test holder carries @ClientGameTest plus
        // both @Only and @Disabled — all three are build-time-only and must be
        // gone from a shipped JAR (same contract as @DataGen).
        byte[] original = TestClassFactory.gameTestClass("com.example.FooTest", true, true, true);
        Set<String> before = annotationsOf(original);
        assertTrue(before.contains(AnnotationDescriptors.CLIENT_GAME_TEST));
        assertTrue(before.contains(AnnotationDescriptors.ONLY));
        assertTrue(before.contains(AnnotationDescriptors.DISABLED));

        byte[] stripped = ApiAnnotationStripper.stripClassBytes(original);
        Set<String> after = annotationsOf(stripped);
        assertFalse(after.contains(AnnotationDescriptors.CLIENT_GAME_TEST),
                "@ClientGameTest should be stripped");
        assertFalse(after.contains(AnnotationDescriptors.ONLY), "@Only should be stripped");
        assertFalse(after.contains(AnnotationDescriptors.DISABLED), "@Disabled should be stripped");
    }

    @Test
    void stripsEntrypointAtTypeMethodAndFieldLevels() {
        byte[] type = TestClassFactory.classWithTypeEntrypoint("com.example.Main", "main");
        byte[] method = TestClassFactory.classWithMethodEntrypoint("com.example.Client", "onInit", "client");
        byte[] field = TestClassFactory.classWithFieldEntrypoint("com.example.Server", "INSTANCE", "server");

        for (byte[] cls : new byte[][]{type, method, field}) {
            assertTrue(annotationsOf(cls).contains(AnnotationDescriptors.ENTRYPOINT));
            byte[] stripped = ApiAnnotationStripper.stripClassBytes(cls);
            assertFalse(annotationsOf(stripped).contains(AnnotationDescriptors.ENTRYPOINT),
                    "@Entrypoint should be stripped at every target level");
        }
    }

    @Test
    void leavesLoaderModUntouchedAndReportsNoChange() {
        // @Mod (FML) is runtime-load-bearing — it must NOT be stripped, and a
        // class carrying only it should report "no rewrite needed" (null).
        byte[] original = TestClassFactory.classWithNeoForgeMod("com.example.Mod", "examplemod");
        assertNull(ApiAnnotationStripper.stripClassBytes(original),
                "a class with no Allay build-time annotations should not be rewritten");
        assertTrue(annotationsOf(original).contains(AnnotationDescriptors.NEOFORGE_MOD));
    }

    @Test
    void stripFromJar_rewritesOnlyAffectedClassesAndPreservesResources(@TempDir Path tempDir) throws IOException {
        Path jar = tempDir.resolve("mod.jar");
        byte[] mixinWithEnv = TestClassFactory.mixinClass(
                "com.example.FooMixin", new String[0], true, "CLIENT", "net.minecraft.Foo");
        byte[] plainMod = TestClassFactory.classWithNeoForgeMod("com.example.Mod", "examplemod");
        String resource = "{\"hello\":\"world\"}";

        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            writeEntry(out, "com/example/FooMixin.class", mixinWithEnv);
            writeEntry(out, "com/example/Mod.class", plainMod);
            writeEntry(out, "data/example/thing.json", resource.getBytes());
        }

        int rewritten = ApiAnnotationStripper.stripFromJar(jar);
        assertEquals(1, rewritten, "only the @MixinEnv-carrying class should be rewritten");

        try (ZipFile zip = new ZipFile(jar.toFile())) {
            byte[] strippedMixin = zip.getInputStream(zip.getEntry("com/example/FooMixin.class")).readAllBytes();
            assertFalse(annotationsOf(strippedMixin).contains(AnnotationDescriptors.MIXIN_ENV));
            assertTrue(annotationsOf(strippedMixin).contains(AnnotationDescriptors.MIXIN));

            byte[] mod = zip.getInputStream(zip.getEntry("com/example/Mod.class")).readAllBytes();
            assertTrue(annotationsOf(mod).contains(AnnotationDescriptors.NEOFORGE_MOD));

            String json = new String(zip.getInputStream(zip.getEntry("data/example/thing.json")).readAllBytes());
            assertEquals(resource, json, "non-class resources must be left untouched");
        }
    }

    @Test
    void stripFromJar_missingFileIsNoOp(@TempDir Path tempDir) throws IOException {
        assertEquals(0, ApiAnnotationStripper.stripFromJar(tempDir.resolve("does-not-exist.jar")));
    }

    /** True when the raw class bytes contain the given (UTF-8) string — catches constant-pool entries. */
    private static boolean rawContains(byte[] classBytes, String needle) {
        return new String(classBytes, java.nio.charset.StandardCharsets.ISO_8859_1).contains(needle);
    }

    /** Collect the {@code name} field of every InnerClasses record. */
    private static java.util.List<String> innerClassesOf(byte[] classBytes) {
        java.util.List<String> names = new java.util.ArrayList<>();
        new ClassReader(classBytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public void visitInnerClass(String name, String outerName, String innerName, int access) {
                names.add(name);
            }
        }, 0);
        return names;
    }

    private static void writeEntry(ZipOutputStream out, String name, byte[] bytes) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(bytes);
        out.closeEntry();
    }

    /** Collect every annotation descriptor present at class, method, or field level. */
    private static Set<String> annotationsOf(byte[] classBytes) {
        Set<String> descriptors = new LinkedHashSet<>();
        new ClassReader(classBytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                descriptors.add(descriptor);
                return null;
            }

            @Override
            public MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                        descriptors.add(descriptor);
                        return null;
                    }
                };
            }

            @Override
            public FieldVisitor visitField(int a, String n, String d, String s, Object v) {
                return new FieldVisitor(Opcodes.ASM9) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                        descriptors.add(descriptor);
                        return null;
                    }
                };
            }
        }, 0);
        return descriptors;
    }
}
