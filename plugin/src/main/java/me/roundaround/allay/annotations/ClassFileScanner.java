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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Walks .class files (in a directory or JAR) with ASM and collects the
 * annotations Allay's auto-registration cares about.
 *
 * <p>Stateful accumulator pattern: call {@link #scan(Path)} one or more
 * times with project class output dirs and/or library JARs, then call
 * {@link #build()} to resolve the cross-class relationships
 * (interface → target class via implementing mixins) and snapshot a
 * {@link ScanResult}. The same scanner instance can fold project + library
 * scans into one result so the consumer's manifest can include library
 * mixins.
 *
 * <p>Game-class env refinement plugs in at {@link #build(Function)}:
 * pass a target-FQN → env lookup and any mixin without an explicit
 * {@code @MixinEnv} override has its env resolved from the consensus of its
 * targets' game-class annotations ({@code @Environment} on Fabric,
 * {@code @OnlyIn} on NeoForge / Forge — see
 * {@link #scanGameClassesForEnv(Path, Set)}). Callers that don't have a
 * game JAR available use the zero-arg {@link #build()} which defaults every
 * non-overridden mixin to {@code "mixins"} (common).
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

    /**
     * Class FQNs marked with {@code @DataGen} — data-generation providers
     * handed to the loader-neutral {@code runData} launcher. Recorded in the
     * scan output but never folded into entrypoints / mixins / the manifest;
     * build-time only.
     */
    private final Set<String> datagenProviders = new LinkedHashSet<>();

    /**
     * Class FQNs marked with {@code @ClientGameTest} — end-to-end client game
     * tests handed to the {@code runClientGameTests} launcher. Recorded in the scan
     * output but never folded into entrypoints / mixins / the manifest;
     * build-time only.
     */
    private final Set<String> clientGameTests = new LinkedHashSet<>();

    /**
     * Class FQNs marked with {@code @ServerGameTest} — headless server game-test
     * holders handed to the {@code runServerGameTests} launcher. Recorded in the scan
     * output but never folded into entrypoints / mixins / the manifest;
     * build-time only.
     */
    private final Set<String> serverGameTests = new LinkedHashSet<>();

    /**
     * Class FQNs marked with {@code @IntegrationGameTest} — two-process client+server
     * integration tests handed to the {@code runIntegrationTests} launcher (and kept
     * out of {@code runClientGameTests}). Recorded in the scan output but never folded
     * into entrypoints / mixins / the manifest; build-time only.
     */
    private final Set<String> integrationGameTests = new LinkedHashSet<>();

    /**
     * Class FQNs marked with {@code @Only} — game tests the run should focus on.
     * Side-agnostic: which run ({@code runClientGameTests} / {@code runServerGameTests}) it
     * scopes is decided by membership in {@link #clientGameTests} /
     * {@link #serverGameTests}. Recorded in the scan output, applied by
     * {@code GameTestConfigurator}; build-time only.
     */
    private final Set<String> onlyGameTests = new LinkedHashSet<>();

    /**
     * Class FQNs marked with {@code @Disabled} — game tests the run should skip.
     * Same side-agnostic record as {@link #onlyGameTests}; {@code @Disabled} wins
     * over {@code @Only} on the same class. Build-time only.
     */
    private final Set<String> disabledGameTests = new LinkedHashSet<>();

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

    // Scan order reaches the emitted manifest and mixin configs, so it is sorted
    // rather than left to Files.walk / JarFile enumeration — both vary by
    // filesystem, and an unsorted walk makes the build output machine-dependent.
    private void scanDirectory(Path dir) throws IOException {
        List<Path> classFiles;
        try (Stream<Path> files = Files.walk(dir)) {
            classFiles = files
                    .filter(file -> Files.isRegularFile(file) && file.toString().endsWith(".class"))
                    .sorted(Comparator.comparing(dir::relativize, Comparator.comparing(Path::toString)))
                    .toList();
        }
        for (Path file : classFiles) {
            scanClassFile(file);
        }
    }

    private void scanJar(Path jar) throws IOException {
        try (JarFile jf = new JarFile(jar.toFile())) {
            List<JarEntry> entries = jf.stream()
                    .filter(entry -> !entry.isDirectory() && entry.getName().endsWith(".class"))
                    .sorted(Comparator.comparing(JarEntry::getName))
                    .toList();
            for (JarEntry entry : entries) {
                try (InputStream is = jf.getInputStream(entry)) {
                    scanBytes(is.readAllBytes());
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
     * Union of every target class FQN recorded by the scanner so far. Used by
     * {@link ProcessAnnotationsTask} to drive the game-class env scan
     * (only the classes any project mixin actually targets get visited in the
     * game JAR — full-jar walks would be wasted work given mixin maps are
     * always a small fraction of the game's class count). Read-only; the
     * snapshot is safe to consume before calling {@link #build(Function)}.
     */
    public Set<String> getMixinTargets() {
        Set<String> all = new LinkedHashSet<>();
        for (List<String> targets : mixinTargets.values()) {
            all.addAll(targets);
        }
        return Collections.unmodifiableSet(all);
    }

    /**
     * Snapshot the accumulated state into a {@link ScanResult} without any
     * game-class env refinement — every mixin without an explicit
     * {@code @MixinEnv} override defaults to {@code "mixins"} (common).
     * Equivalent to {@link #build(Function)} with a lookup that returns
     * {@code null} for every target.
     */
    public ScanResult build() {
        return build(target -> null);
    }

    /**
     * Snapshot the accumulated state into a {@link ScanResult}, resolving
     * the cross-class relationships:
     * <ul>
     *   <li>Each mixin's env comes from one of three sources, in priority order:
     *     <ol>
     *       <li>An explicit {@code @MixinEnv} override on the mixin class — used verbatim.</li>
     *       <li>Consensus across the mixin's targets when {@code gameClassEnvLookup}
     *           returns a non-null env for every target and they all agree
     *           The lookup is typically populated by
     *           {@link #scanGameClassesForEnv(Path, Set)} against the game JAR.</li>
     *       <li>{@code "mixins"} (common) when targets disagree, any target's lookup
     *           returns {@code null}, or the mixin has no targets.</li>
     *     </ol>
     *   </li>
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
     *
     * @param gameClassEnvLookup target class FQN → resolved env ({@code "client"} /
     *                           {@code "server"}) or {@code null} when the class
     *                           carries no env-strip annotation (or isn't in the
     *                           game JAR at all). Must be non-null; pass
     *                           {@code target -> null} to opt out of refinement.
     */
    public ScanResult build(Function<String, String> gameClassEnvLookup) {
        Map<String, ScanResult.MixinInfo> mixins = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : mixinTargets.entrySet()) {
            String env;
            if (mixinEnvOverrides.containsKey(entry.getKey())) {
                env = mixinEnvOverrides.get(entry.getKey());
            } else {
                env = resolveEnvFromTargets(entry.getValue(), gameClassEnvLookup);
            }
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
                Collections.unmodifiableMap(new LinkedHashMap<>(modAnnotations)),
                List.copyOf(datagenProviders),
                List.copyOf(clientGameTests),
                List.copyOf(serverGameTests),
                List.copyOf(onlyGameTests),
                List.copyOf(disabledGameTests),
                List.copyOf(integrationGameTests));
    }

    private void recordEntrypoint(String type, String reference) {
        entrypoints.computeIfAbsent(type, k -> new ArrayList<>()).add(reference);
    }

    /**
     * Consensus rule: a mixin's env is the value all its targets agree on,
     * or {@code "mixins"} (common) if any target's lookup returns {@code null}
     * (no annotation, class missing from the game JAR) or any pair of targets
     * disagrees. A target-less mixin (shouldn't happen — every {@code @Mixin}
     * the scanner records had at least one entry) falls through to common too.
     */
    private static String resolveEnvFromTargets(List<String> targets, Function<String, String> lookup) {
        if (targets.isEmpty()) {
            return "mixins";
        }
        String agreed = null;
        for (String target : targets) {
            String env = lookup.apply(target);
            if (env == null) {
                return "mixins";
            }
            if (agreed == null) {
                agreed = env;
            } else if (!agreed.equals(env)) {
                return "mixins";
            }
        }
        return agreed;
    }

    /**
     * Scans the given game JAR (corpus #2) for env-strip annotations
     * on the named target classes. Visits only the entries whose internal name
     * matches a target FQN; entries outside the target set are skipped without
     * being parsed. The result map's keys are exactly the supplied target FQNs
     * that (a) were found in the JAR AND (b) carried a recognized env-strip
     * annotation. Targets missing from the JAR, or present but unannotated,
     * are absent from the result (which the {@link #build(Function)} consensus
     * rule treats the same way — null → common).
     *
     * <p>Recognized annotations:
     * <ul>
     *   <li>{@code @net.fabricmc.api.Environment(EnvType.CLIENT|SERVER)} —
     *       Fabric's env-strip marker on a stripped Mojang JAR.</li>
     *   <li>{@code @net.neoforged.api.distmarker.OnlyIn(Dist.CLIENT|DEDICATED_SERVER)} —
     *       NeoForge's marker on the userdev JAR.</li>
     *   <li>{@code @net.minecraftforge.api.distmarker.OnlyIn(Dist.CLIENT|DEDICATED_SERVER)} —
     *       Forge's marker on the userdev JAR.</li>
     * </ul>
     * Allay wires this against the interface-injection-patched joined MC JAR
     * (a stitch-merged jar on Fabric, an installertools / binpatched jar on
     * NeoForge / Forge), which DOES carry the loader's env-strip annotations on
     * side-specific classes — so refinement is live. Mojang's raw download
     * carries none of these by construction (vanilla ships no loader-side
     * annotations); pointing this method at it returns an empty map, which
     * propagates through {@link #build(Function)} as "every mixin defaults to
     * common" — the safe degenerate outcome.
     */
    public static Map<String, String> scanGameClassesForEnv(Path gameJar, Set<String> targetFqns)
            throws IOException {
        Map<String, String> result = new LinkedHashMap<>();
        if (targetFqns.isEmpty() || gameJar == null || !Files.isRegularFile(gameJar)) {
            return result;
        }
        Map<String, String> internalToFqn = new HashMap<>();
        Set<String> targetEntryNames = new HashSet<>();
        for (String fqn : targetFqns) {
            String internal = fqn.replace('.', '/');
            internalToFqn.put(internal, fqn);
            targetEntryNames.add(internal + ".class");
        }
        try (JarFile jf = new JarFile(gameJar.toFile())) {
            for (JarEntry entry : (Iterable<JarEntry>) jf.stream()::iterator) {
                if (entry.isDirectory() || !targetEntryNames.contains(entry.getName())) {
                    continue;
                }
                String internal = entry.getName().substring(0, entry.getName().length() - 6);
                String fqn = internalToFqn.get(internal);
                try (InputStream is = jf.getInputStream(entry)) {
                    String env = readEnvAnnotation(is.readAllBytes());
                    if (env != null) {
                        result.put(fqn, env);
                    }
                }
            }
        }
        return result;
    }

    private static String readEnvAnnotation(byte[] classBytes) {
        String[] resolved = new String[1];
        ClassReader cr = new ClassReader(classBytes);
        cr.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                String expectedEnum = switch (descriptor) {
                    case AnnotationDescriptors.FABRIC_ENVIRONMENT ->
                            AnnotationDescriptors.FABRIC_ENV_TYPE_ENUM_INTERNAL;
                    case AnnotationDescriptors.NEOFORGE_ONLY_IN ->
                            AnnotationDescriptors.NEOFORGE_DIST_ENUM_INTERNAL;
                    case AnnotationDescriptors.FORGE_ONLY_IN ->
                            AnnotationDescriptors.FORGE_DIST_ENUM_INTERNAL;
                    default -> null;
                };
                if (expectedEnum == null) {
                    return null;
                }
                final String enumDesc = "L" + expectedEnum + ";";
                return new AnnotationVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitEnum(String name, String enumDescriptor, String value) {
                        if (!"value".equals(name) || !enumDesc.equals(enumDescriptor)) {
                            return;
                        }
                        // Fabric: EnvType.{CLIENT,SERVER}. NeoForge / Forge: Dist.{CLIENT,DEDICATED_SERVER}.
                        // Map both onto Allay's "client" / "server" canonical strings; anything else
                        // (a future enum value) leaves env unresolved → consensus rule yields common.
                        resolved[0] = switch (value) {
                            case "CLIENT" -> "client";
                            case "SERVER", "DEDICATED_SERVER" -> "server";
                            default -> resolved[0];
                        };
                    }
                };
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return resolved[0];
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
                case AnnotationDescriptors.DATAGEN -> {
                    datagenProviders.add(classFqn);
                    yield null;
                }
                case AnnotationDescriptors.CLIENT_GAME_TEST -> {
                    clientGameTests.add(classFqn);
                    yield null;
                }
                case AnnotationDescriptors.SERVER_GAME_TEST -> {
                    serverGameTests.add(classFqn);
                    yield null;
                }
                case AnnotationDescriptors.INTEGRATION_GAME_TEST -> {
                    integrationGameTests.add(classFqn);
                    yield null;
                }
                case AnnotationDescriptors.ONLY -> {
                    onlyGameTests.add(classFqn);
                    yield null;
                }
                case AnnotationDescriptors.DISABLED -> {
                    disabledGameTests.add(classFqn);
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
                            // Inner classes collapse to outer.
                            int dollar = internal.indexOf('$');
                            if (dollar >= 0) {
                                internal = internal.substring(0, dollar);
                            }
                            targets.add(internal.replace('/', '.'));
                        } else if (value instanceof String s) {
                            // String-literal targets are taken verbatim.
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
