package me.roundaround.allay.annotations;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Walks .class files (in a directory or JAR) with ASM and collects the
 * annotations Allay's auto-registration cares about (SPEC §5.6).
 *
 * <p>Stateful accumulator pattern: call {@link #scan(Path)} one or more
 * times with project class output dirs and/or library JARs, then call
 * {@link #build()} to resolve the cross-class relationships
 * (interface → target class via implementing mixins) and snapshot a
 * {@link ScanResult}. The same scanner instance can fold project + library
 * scans into one result so the consumer's manifest can include library
 * mixins (Phase 11).
 *
 * <p>Game-class scanning for Fabric's {@code @Environment} (Phase 8b) will
 * extend this scanner by feeding the game JAR through after project +
 * library, then refining mixin envs from the recorded {@code @Environment}
 * findings on the target classes.
 */
public final class ClassFileScanner {

    /** type ("main"/"client"/etc.) → list of references. */
    private final Map<String, List<String>> entrypoints = new LinkedHashMap<>();

    /** mixin class FQN → its target class FQNs. */
    private final Map<String, List<String>> mixinTargets = new LinkedHashMap<>();

    /** mixin class FQN → resolved {@code @Environment}-style env override. */
    private final Map<String, String> mixinEnvOverrides = new LinkedHashMap<>();

    /** Interface FQNs marked with {@code @InjectedInterface}. */
    private final Set<String> injectedInterfaces = new LinkedHashSet<>();

    /** mixin class FQN → interface FQNs it implements. */
    private final Map<String, List<String>> mixinImplements = new LinkedHashMap<>();

    /**
     * FML {@code @Mod} class FQN → the modId declared on the annotation.
     * NeoForge and Forge expose mod entrypoints by class-discovery rather
     * than a manifest registry; the scanner records both annotation
     * variants here so {@link #build()} can fold the class into the
     * {@code main} entrypoint bucket and the TOML patcher can validate the
     * value against the configured {@code mod_id}.
     */
    private final Map<String, String> modAnnotations = new LinkedHashMap<>();

    public void scan(Path source) throws IOException {
        if (Files.isDirectory(source)) {
            scanDirectory(source);
        } else if (source.toString().endsWith(".jar")) {
            scanJar(source);
        } else if (Files.isRegularFile(source) && source.toString().endsWith(".class")) {
            scanClassFile(source);
        }
        // Silently skip non-class, non-jar regular files — directories may contain
        // resources and we should only care about bytecode.
    }

    private void scanDirectory(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                if (Files.isRegularFile(file) && file.toString().endsWith(".class")) {
                    scanClassFile(file);
                }
            }
        }
    }

    private void scanJar(Path jar) throws IOException {
        try (JarFile jf = new JarFile(jar.toFile())) {
            for (JarEntry entry : (Iterable<JarEntry>) jf.stream()::iterator) {
                if (!entry.isDirectory() && entry.getName().endsWith(".class")) {
                    try (InputStream is = jf.getInputStream(entry)) {
                        scanBytes(is.readAllBytes());
                    }
                }
            }
        }
    }

    private void scanClassFile(Path file) throws IOException {
        scanBytes(Files.readAllBytes(file));
    }

    private void scanBytes(byte[] bytes) {
        ClassReader cr;
        try {
            cr = new ClassReader(bytes);
        } catch (IllegalArgumentException ex) {
            // ASM throws IAE("Unsupported class file major version N") for
            // class files newer than the bundled ASM supports. Wrap with the
            // major-version → Java-version → ASM-bump-target hint so a future
            // JDK rev (and the consumer's resulting confusing stack trace)
            // points straight at the fix.
            int major = bytes.length >= 8 ? ((bytes[6] & 0xFF) << 8) | (bytes[7] & 0xFF) : -1;
            throw new IllegalStateException(
                    "ASM " + asmVersion() + " can't parse class file major version " + major
                            + " (Java " + (major - 44) + ")."
                            + " Bump the `asm` version in gradle/libs.versions.toml — see"
                            + " https://asm.ow2.io/versions.html for the supported-Java table.",
                    ex);
        }
        cr.accept(new ScanningClassVisitor(),
                ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    /**
     * ASM exposes its own version via {@link Opcodes#ASM10_EXPERIMENTAL}-
     * style constants but no clean string lookup. Read the version from the
     * library's manifest at diagnostic time so the error message stays
     * accurate when {@code libs.versions.toml} bumps without anyone
     * touching this scanner.
     */
    private static String asmVersion() {
        Package pkg = ClassReader.class.getPackage();
        String version = pkg == null ? null : pkg.getImplementationVersion();
        return version == null ? "(unknown)" : version;
    }

    /**
     * Snapshot the accumulated state into a {@link ScanResult}, resolving
     * the cross-class relationships:
     * <ul>
     *   <li>Each mixin's env defaults to {@code "mixins"} (common) when no
     *       {@code @MixinEnv} override is recorded. Phase 8b will refine
     *       this from game-class {@code @Environment} once that scan lands.</li>
     *   <li>Each {@code @InjectedInterface} interface gets the union of
     *       targets from every mixin class that implements it.</li>
     *   <li>Every recorded FML {@code @Mod} class is folded into the
     *       {@code main} entrypoint bucket (skipping FQNs already present
     *       so an explicit {@code @Entrypoint(MAIN)} on the same class
     *       isn't double-counted). NeoForge and Forge have no manifest-
     *       level entrypoint registry, so {@code @Mod} *is* the
     *       registration; reporting parity with Fabric falls out of this
     *       fold.</li>
     * </ul>
     * Maps preserve insertion order so the rendered JSON is deterministic
     * across builds.
     */
    public ScanResult build() {
        Map<String, ScanResult.MixinInfo> mixins = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : mixinTargets.entrySet()) {
            String env = mixinEnvOverrides.getOrDefault(entry.getKey(), "mixins");
            mixins.put(entry.getKey(),
                    new ScanResult.MixinInfo(env, List.copyOf(entry.getValue())));
        }

        Map<String, List<String>> injected = new LinkedHashMap<>();
        for (String iface : injectedInterfaces) {
            Set<String> targets = new LinkedHashSet<>();
            for (Map.Entry<String, List<String>> impl : mixinImplements.entrySet()) {
                if (impl.getValue().contains(iface)) {
                    targets.addAll(mixinTargets.getOrDefault(impl.getKey(), List.of()));
                }
            }
            if (!targets.isEmpty()) {
                injected.put(iface, List.copyOf(targets));
            }
        }

        Map<String, List<String>> entrypointsCopy = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : entrypoints.entrySet()) {
            entrypointsCopy.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }
        if (!modAnnotations.isEmpty()) {
            List<String> mainBucket = entrypointsCopy.computeIfAbsent("main", k -> new ArrayList<>());
            for (String modClassFqn : modAnnotations.keySet()) {
                if (!mainBucket.contains(modClassFqn)) {
                    mainBucket.add(modClassFqn);
                }
            }
        }
        // Freeze each bucket now that the @Mod fold has happened.
        Map<String, List<String>> entrypointsOut = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : entrypointsCopy.entrySet()) {
            entrypointsOut.put(entry.getKey(), List.copyOf(entry.getValue()));
        }

        return new ScanResult(
                Collections.unmodifiableMap(entrypointsOut),
                Collections.unmodifiableMap(mixins),
                Collections.unmodifiableMap(injected),
                Collections.unmodifiableMap(new LinkedHashMap<>(modAnnotations)));
    }

    private void recordEntrypoint(String type, String reference) {
        entrypoints.computeIfAbsent(type, k -> new ArrayList<>()).add(reference);
    }

    /** ASM ClassVisitor that dispatches per-element annotation visitors. */
    private final class ScanningClassVisitor extends ClassVisitor {
        private String classFqn;
        private String[] interfaces;

        ScanningClassVisitor() {
            super(Opcodes.ASM9);
        }

        @Override
        public void visit(int version, int access, String name, String signature,
                          String superName, String[] interfaces) {
            this.classFqn = name.replace('/', '.');
            this.interfaces = interfaces;
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            return switch (descriptor) {
                case AnnotationDescriptors.ENTRYPOINT -> new EntrypointAnnotationVisitor(classFqn);
                case AnnotationDescriptors.MIXIN -> new MixinAnnotationVisitor(classFqn);
                case AnnotationDescriptors.MIXIN_ENV -> new MixinEnvAnnotationVisitor(classFqn);
                case AnnotationDescriptors.INJECTED_INTERFACE -> {
                    injectedInterfaces.add(classFqn);
                    yield null;
                }
                case AnnotationDescriptors.NEOFORGE_MOD,
                     AnnotationDescriptors.FORGE_MOD -> new ModAnnotationVisitor(classFqn);
                default -> null;
            };
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                         String signature, String[] exceptions) {
            return new ScanningMethodVisitor(classFqn, name);
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor,
                                       String signature, Object value) {
            return new ScanningFieldVisitor(classFqn, name);
        }

        @Override
        public void visitEnd() {
            // Record implements clauses for mixin classes so injected-interface targets can
            // be resolved at build() time. Non-mixin classes are ignored to keep the map small.
            if (mixinTargets.containsKey(classFqn) && interfaces != null) {
                List<String> ifaces = Arrays.stream(interfaces)
                        .map(internal -> internal.replace('/', '.'))
                        .toList();
                mixinImplements.put(classFqn, ifaces);
            }
        }
    }

    private final class ScanningMethodVisitor extends MethodVisitor {
        private final String classFqn;
        private final String memberName;

        ScanningMethodVisitor(String classFqn, String memberName) {
            super(Opcodes.ASM9);
            this.classFqn = classFqn;
            this.memberName = memberName;
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            if (AnnotationDescriptors.ENTRYPOINT.equals(descriptor)) {
                return new EntrypointAnnotationVisitor(classFqn + "::" + memberName);
            }
            return null;
        }
    }

    private final class ScanningFieldVisitor extends FieldVisitor {
        private final String classFqn;
        private final String memberName;

        ScanningFieldVisitor(String classFqn, String memberName) {
            super(Opcodes.ASM9);
            this.classFqn = classFqn;
            this.memberName = memberName;
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            if (AnnotationDescriptors.ENTRYPOINT.equals(descriptor)) {
                return new EntrypointAnnotationVisitor(classFqn + "::" + memberName);
            }
            return null;
        }
    }

    private final class EntrypointAnnotationVisitor extends AnnotationVisitor {
        private final String reference;

        EntrypointAnnotationVisitor(String reference) {
            super(Opcodes.ASM9);
            this.reference = reference;
        }

        @Override
        public void visit(String name, Object value) {
            if ("value".equals(name) && value instanceof String type) {
                recordEntrypoint(type, reference);
            }
        }
    }

    private final class MixinAnnotationVisitor extends AnnotationVisitor {
        private final String mixinClassFqn;
        private final List<String> targets = new ArrayList<>();

        MixinAnnotationVisitor(String mixinClassFqn) {
            super(Opcodes.ASM9);
            this.mixinClassFqn = mixinClassFqn;
        }

        @Override
        public AnnotationVisitor visitArray(String name) {
            // SpongePowered's @Mixin uses both `value` (Class[] targets) and
            // `targets` (String[] string-named targets). Either populates the same list.
            if ("value".equals(name) || "targets".equals(name)) {
                return new AnnotationVisitor(Opcodes.ASM9) {
                    @Override
                    public void visit(String n, Object value) {
                        if (value instanceof Type type) {
                            String internal = type.getInternalName();
                            // Inner classes collapse to outer per SPEC §5.6.
                            int dollar = internal.indexOf('$');
                            if (dollar >= 0) {
                                internal = internal.substring(0, dollar);
                            }
                            targets.add(internal.replace('/', '.'));
                        } else if (value instanceof String s) {
                            // String-literal targets are taken verbatim per SPEC §5.6.
                            targets.add(s);
                        }
                    }
                };
            }
            return null;
        }

        @Override
        public void visitEnd() {
            if (!targets.isEmpty()) {
                mixinTargets.put(mixinClassFqn, targets);
            }
        }
    }

    private final class ModAnnotationVisitor extends AnnotationVisitor {
        private final String classFqn;

        ModAnnotationVisitor(String classFqn) {
            super(Opcodes.ASM9);
            this.classFqn = classFqn;
        }

        @Override
        public void visit(String name, Object value) {
            // The annotation has a single `value()` element holding the modId.
            // A class without an explicit value can't compile (the annotation
            // requires it), so we don't need a missing-value fallback here —
            // every recorded entry has a non-null modId string.
            if ("value".equals(name) && value instanceof String modId) {
                modAnnotations.put(classFqn, modId);
            }
        }
    }

    private final class MixinEnvAnnotationVisitor extends AnnotationVisitor {
        private final String mixinClassFqn;

        MixinEnvAnnotationVisitor(String mixinClassFqn) {
            super(Opcodes.ASM9);
            this.mixinClassFqn = mixinClassFqn;
        }

        @Override
        public void visitEnum(String name, String descriptor, String value) {
            if ("value".equals(name) && descriptor.equals("L" + AnnotationDescriptors.MIXIN_ENV_ENUM_INTERNAL + ";")) {
                String env = switch (value) {
                    case "CLIENT" -> "client";
                    case "SERVER" -> "server";
                    default -> "mixins";  // COMMON
                };
                mixinEnvOverrides.put(mixinClassFqn, env);
            }
        }
    }
}
