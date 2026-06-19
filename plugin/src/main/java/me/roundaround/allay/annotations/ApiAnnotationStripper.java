package me.roundaround.allay.annotations;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Removes Allay's build-time-only API annotations from the {@code .class}
 * entries of an assembled mod JAR (the strip half of the annotation pipeline).
 *
 * <p>{@link me.roundaround.allay.api.Entrypoint @Entrypoint},
 * {@link me.roundaround.allay.api.MixinEnv @MixinEnv}, and
 * {@link me.roundaround.allay.api.InjectedInterface @InjectedInterface}
 * are all {@link java.lang.annotation.RetentionPolicy#CLASS} by necessity:
 * {@link ClassFileScanner} reads them straight from compiled bytecode, so
 * {@code SOURCE} retention would make them invisible to the scanner. The
 * trade-off is that they survive into the consumer's compiled classes — and
 * the {@code me.roundaround.allay.api.*} types they reference are
 * {@code compileOnly}, never bundled. Left in the shipped JAR, SpongePowered
 * Mixin's annotation scanner walks a mixin class carrying {@code @MixinEnv}
 * and logs
 * <pre>Error loading class: me/roundaround/allay/api/MixinEnv$Env
 * (java.lang.ClassNotFoundException ...)</pre>
 * for every such class. (The loaders' own {@code @Mod} markers, which ARE
 * runtime-retained and load-bearing, are deliberately NOT in the strip set.)
 *
 * <p>By the time a JAR is assembled every build-time consumer of these
 * annotations has already run — the scan ({@code processAnnotations}),
 * mixin-config generation, and interface-injection manifest emission all
 * happen earlier in the pipeline — so the annotations are pure dead weight
 * plus a runtime warning source. This stripper runs as a {@code doLast} on
 * the artifact-producing task (the plain {@code jar} for a non-bundling
 * consumer, {@code shadowJar} for a bundling one) and rewrites each affected
 * class in place via a zip filesystem, the same artifact-post-processing
 * shape {@code LibraryBundleConfigurator.rewriteLibraryResources} uses.
 *
 * <p>It is NOT run on library / loader-neutral JARs: a downstream consumer
 * scans the bundled library for {@code @InjectedInterface} (corpus
 * #3), so a library must keep that annotation. A library JAR is never loaded
 * directly — only bundled-and-relocated into a consumer — and the consumer's
 * own {@code shadowJar} strip cleans the relocated library classes before
 * they ship, so leaving a library JAR's markers intact is harmless.
 */
public final class ApiAnnotationStripper {

    /**
     * The build-time-only Allay annotation descriptors to drop. Mirrors the
     * subset of {@link AnnotationDescriptors} that originates in Allay's own
     * API jar; the loader-owned descriptors ({@code @Mixin}, {@code @Mod},
     * {@code @Environment} / {@code @OnlyIn}) are intentionally excluded —
     * they're either runtime-load-bearing or live on the game/loader, not
     * on the consumer's bytecode.
     */
    static final Set<String> STRIPPED_DESCRIPTORS = Set.of(
            AnnotationDescriptors.ENTRYPOINT,
            AnnotationDescriptors.MIXIN_ENV,
            AnnotationDescriptors.INJECTED_INTERFACE,
            AnnotationDescriptors.DATAGEN,
            AnnotationDescriptors.CLIENT_GAME_TEST,
            AnnotationDescriptors.SERVER_GAME_TEST,
            AnnotationDescriptors.INTEGRATION_GAME_TEST,
            AnnotationDescriptors.ONLY,
            AnnotationDescriptors.DISABLED);

    /**
     * Internal names ({@code me/roundaround/allay/api/MixinEnv}) of the
     * stripped annotation types, derived from {@link #STRIPPED_DESCRIPTORS}.
     * Used to drop the now-orphaned {@code InnerClasses} entries an enum-
     * valued annotation leaves behind: {@code @MixinEnv(Env.CLIENT)} makes
     * javac emit an {@code InnerClasses} record for {@code MixinEnv$Env},
     * and that record keeps {@code MixinEnv$Env} / {@code MixinEnv} alive in
     * the constant pool even after the annotation attribute is dropped. The
     * JVM doesn't eagerly load classes named in {@code InnerClasses}, so the
     * leftover doesn't reproduce the {@code ClassNotFoundException}, but it's
     * a dangling reference to a class the JAR doesn't bundle — strip it so
     * the shipped bytecode carries no trace of the compileOnly API.
     */
    private static final Set<String> STRIPPED_INTERNAL_NAMES = STRIPPED_DESCRIPTORS.stream()
            // "Lme/roundaround/allay/api/MixinEnv;" -> "me/roundaround/allay/api/MixinEnv"
            .map(d -> d.substring(1, d.length() - 1))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());

    private ApiAnnotationStripper() {
    }

    /**
     * Strip the build-time annotations from every {@code .class} entry in
     * {@code jarFile}, rewriting the JAR in place. Entries that carry none
     * of the stripped annotations are left byte-for-byte untouched.
     *
     * @return the number of class entries actually rewritten (for logging);
     *         {@code 0} when the JAR is missing or nothing matched.
     */
    public static int stripFromJar(Path jarFile) throws IOException {
        if (jarFile == null || !Files.isRegularFile(jarFile)) {
            return 0;
        }
        int rewritten = 0;
        URI uri = URI.create("jar:" + jarFile.toUri());
        try (FileSystem fs = FileSystems.newFileSystem(uri, Map.of())) {
            List<Path> classFiles = new ArrayList<>();
            for (Path root : fs.getRootDirectories()) {
                try (Stream<Path> walk = Files.walk(root)) {
                    walk.filter(Files::isRegularFile)
                            .filter(p -> p.toString().endsWith(".class"))
                            .forEach(classFiles::add);
                }
            }
            for (Path classFile : classFiles) {
                byte[] result = stripClassBytes(Files.readAllBytes(classFile));
                if (result != null) {
                    Files.write(classFile, result);
                    rewritten++;
                }
            }
        }
        return rewritten;
    }

    /**
     * Rewrite a single class's bytes with the {@linkplain #STRIPPED_DESCRIPTORS
     * build-time annotations} removed from the class, its methods, and its
     * fields. Returns {@code null} when the class carried none of them, so
     * the caller can skip the write and leave the entry untouched.
     *
     * <p>Package-private for direct unit testing against synthetic bytecode.
     */
    static byte[] stripClassBytes(byte[] classBytes) {
        ClassReader reader = new ClassReader(classBytes);
        ClassWriter writer = new ClassWriter(0);
        StrippingClassVisitor visitor = new StrippingClassVisitor(writer);
        // No SKIP_CODE — method bodies must be preserved; we only drop
        // annotation attributes, never instructions, frames, or maxs.
        reader.accept(visitor, 0);
        return visitor.stripped ? writer.toByteArray() : null;
    }

    private static boolean shouldStrip(String descriptor) {
        return STRIPPED_DESCRIPTORS.contains(descriptor);
    }

    /**
     * True when an {@code InnerClasses} entry naming {@code innerName} (with
     * enclosing {@code outerName}) belongs to one of the stripped annotation
     * types — i.e. it's the {@code MixinEnv$Env}-style orphan a dropped
     * enum-valued annotation leaves behind. Matches the type itself, any
     * nested class of it, or an entry whose outer is the stripped type.
     */
    private static boolean isOrphanedInnerClass(String innerName, String outerName) {
        for (String stripped : STRIPPED_INTERNAL_NAMES) {
            if (innerName != null
                    && (innerName.equals(stripped) || innerName.startsWith(stripped + "$"))) {
                return true;
            }
            if (outerName != null
                    && (outerName.equals(stripped) || outerName.startsWith(stripped + "$"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Pass-through {@link ClassVisitor} that returns {@code null} from
     * {@code visitAnnotation} for the stripped descriptors (which tells ASM
     * to drop the annotation) at the class, method, and field level —
     * {@code @Entrypoint} is the only one with method/field targets, but
     * filtering all three levels uniformly costs nothing. {@code visible}
     * is ignored: the stripped annotations are CLASS-retained, so they
     * arrive with {@code visible == false}, but matching purely on
     * descriptor is both simpler and future-proof.
     */
    private static final class StrippingClassVisitor extends ClassVisitor {
        private boolean stripped;

        StrippingClassVisitor(ClassVisitor delegate) {
            super(Opcodes.ASM9, delegate);
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            if (shouldStrip(descriptor)) {
                stripped = true;
                return null;
            }
            return super.visitAnnotation(descriptor, visible);
        }

        @Override
        public void visitInnerClass(String name, String outerName, String innerName, int access) {
            // Drop the InnerClasses record an enum-valued stripped annotation
            // (e.g. @MixinEnv(Env.CLIENT)) leaves behind, so the relocated /
            // shipped class carries no dangling reference to the compileOnly
            // API type. Other inner-class records pass through untouched.
            if (isOrphanedInnerClass(name, outerName)) {
                stripped = true;
                return;
            }
            super.visitInnerClass(name, outerName, innerName, access);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                         String signature, String[] exceptions) {
            MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
            if (mv == null) {
                return null;
            }
            return new MethodVisitor(Opcodes.ASM9, mv) {
                @Override
                public AnnotationVisitor visitAnnotation(String d, boolean visible) {
                    if (shouldStrip(d)) {
                        stripped = true;
                        return null;
                    }
                    return super.visitAnnotation(d, visible);
                }
            };
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor,
                                       String signature, Object value) {
            FieldVisitor fv = super.visitField(access, name, descriptor, signature, value);
            if (fv == null) {
                return null;
            }
            return new FieldVisitor(Opcodes.ASM9, fv) {
                @Override
                public AnnotationVisitor visitAnnotation(String d, boolean visible) {
                    if (shouldStrip(d)) {
                        stripped = true;
                        return null;
                    }
                    return super.visitAnnotation(d, visible);
                }
            };
        }
    }
}
