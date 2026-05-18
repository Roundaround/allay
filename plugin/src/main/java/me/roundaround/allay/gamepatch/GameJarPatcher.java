package me.roundaround.allay.gamepatch;

import me.roundaround.allay.classtweaker.ClassTweaker;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * AL-015: applies the consumer's interface-injection + class-tweaker
 * directives to Minecraft client bytecode. The output is the
 * compile-time JAR Allay puts on the consumer's compileClasspath — same
 * pattern Fabric Loom uses, so consumer code can reference widened
 * fields / methods and call methods on injected interfaces without
 * compile-time casts.
 *
 * <h2>What gets modified</h2>
 *
 * Every transformation is a signature-level edit on access flags or the
 * class's interface list. The patcher never rewrites method bodies —
 * the compile-time JAR is read by the Java compiler for type info, not
 * executed, and runtime call-site adjustment (private → virtual invoke
 * dispatch when visibility widens) is handled by the loader against
 * the unpatched runtime JAR:
 *
 * <ul>
 *   <li><strong>Interface injection</strong> — adds entries to the
 *       target class's {@code interfaces[]}. Source: the consumer's
 *       {@code @InjectedInterface}-annotated declarations resolved via
 *       {@link me.roundaround.allay.injections.InterfaceInjectionResolver}.</li>
 *   <li><strong>{@code accessible class/field/method}</strong> — strips
 *       {@link Opcodes#ACC_PRIVATE} / {@link Opcodes#ACC_PROTECTED}
 *       and sets {@link Opcodes#ACC_PUBLIC}. Already-public targets
 *       pass through.</li>
 *   <li><strong>{@code extendable class/method}</strong> — strips
 *       {@link Opcodes#ACC_FINAL}.</li>
 *   <li><strong>{@code mutable field}</strong> — strips
 *       {@link Opcodes#ACC_FINAL}.</li>
 *   <li><strong>{@code inject-interface}</strong> — same shape as
 *       interface injection.</li>
 * </ul>
 *
 * <h2>What is NOT modified</h2>
 *
 * <ul>
 *   <li><strong>{@code extend-enum}</strong> is intentionally skipped.
 *       Adding an enum constant at the bytecode level requires
 *       rewriting the static initializer to call the enum's synthetic
 *       constructor, allocating a new {@code $VALUES} array, and
 *       inserting a new {@code public static final} field — none of
 *       which the compile-time view needs, since the runtime loader
 *       creates the constant at class load. Consumer code that wants
 *       to reference the new constant at compile time would need to
 *       fall back to reflection.</li>
 *   <li><strong>Method bodies / call sites.</strong> Visibility
 *       widening can change invocation dispatch (e.g. private → public
 *       method now needs {@code INVOKEVIRTUAL} instead of
 *       {@code INVOKESPECIAL}). Since the patched JAR is compile-only
 *       and the runtime loader rewrites call sites against the
 *       unpatched JAR, the patcher doesn't touch bodies — the Java
 *       compiler only reads signatures.</li>
 * </ul>
 *
 * <h2>Idempotency</h2>
 *
 * Re-patching an already-patched class yields the same output —
 * duplicate-interface insertion is filtered against existing entries,
 * and access flag operations are set / strip operations on a single
 * bit (no flip-flop possible).
 */
public final class GameJarPatcher {

    private GameJarPatcher() {
    }

    /**
     * Apply every edit in {@code plan} that targets the class whose
     * bytecode is {@code classBytes}. Returns the input unmodified
     * when no edit applies — caller can byte-compare to detect the
     * no-op case and pass the JAR entry through without re-encoding.
     */
    public static byte[] patch(byte[] classBytes, PatchPlan plan) {
        if (classBytes == null || classBytes.length == 0 || plan.isEmpty()) {
            return classBytes;
        }
        ClassReader reader = new ClassReader(classBytes);
        String className = reader.getClassName(); // slashed form
        Set<String> ifaces = plan.injectedInterfacesFor(className);
        List<ClassTweaker.Entry> tweakers = plan.tweakerEntriesFor(className);
        if (ifaces.isEmpty() && tweakers.isEmpty()) {
            return classBytes;
        }

        // ClassWriter(reader, 0) enables constant-pool sharing — method
        // bodies / Code attributes copy through at the byte level without
        // ever being parsed, so the patcher only pays for what it actually
        // mutates (class header + access flags + interfaces).
        ClassWriter writer = new ClassWriter(reader, 0);
        ClassVisitor visitor = new PatchingClassVisitor(writer, ifaces, tweakers);
        reader.accept(visitor, 0);
        return writer.toByteArray();
    }

    /**
     * Per-target index. Construction is the only place the slashed-FQN
     * normalization happens, so the per-class lookup hot path doesn't
     * have to do string substitution.
     */
    public record PatchPlan(
            Map<String, Set<String>> injectedInterfacesByTarget,
            Map<String, List<ClassTweaker.Entry>> tweakerEntriesByOwner) {

        public boolean isEmpty() {
            return injectedInterfacesByTarget.isEmpty() && tweakerEntriesByOwner.isEmpty();
        }

        public Set<String> injectedInterfacesFor(String classFqn) {
            return injectedInterfacesByTarget.getOrDefault(classFqn, Set.of());
        }

        public List<ClassTweaker.Entry> tweakerEntriesFor(String classFqn) {
            return tweakerEntriesByOwner.getOrDefault(classFqn, List.of());
        }

        public Set<String> targetedClasses() {
            Set<String> all = new LinkedHashSet<>();
            all.addAll(injectedInterfacesByTarget.keySet());
            all.addAll(tweakerEntriesByOwner.keySet());
            return all;
        }
    }

    /**
     * Build a {@link PatchPlan} from the two upstream data sources.
     * Accepts dotted OR slashed FQNs on either axis and normalizes to
     * slashed form (ASM's internal-name convention).
     *
     * @param interfaceToTargets {@code interface FQN → set of target FQNs}
     *                           — the shape
     *                           {@link me.roundaround.allay.injections.InterfaceInjectionResolver}
     *                           produces.
     * @param classTweaker       parsed Class Tweaker (consumer + library
     *                           entries merged; may be {@code null}).
     */
    public static PatchPlan plan(Map<String, ? extends Collection<String>> interfaceToTargets,
                                 ClassTweaker classTweaker) {
        Map<String, Set<String>> injectByTarget = new TreeMap<>();
        for (var entry : interfaceToTargets.entrySet()) {
            String iface = toSlashed(entry.getKey());
            for (String target : entry.getValue()) {
                injectByTarget.computeIfAbsent(toSlashed(target), k -> new LinkedHashSet<>())
                        .add(iface);
            }
        }
        Map<String, List<ClassTweaker.Entry>> byOwner = new LinkedHashMap<>();
        if (classTweaker != null) {
            for (ClassTweaker.Entry e : classTweaker.entries()) {
                String owner = toSlashed(e.target().owner());
                byOwner.computeIfAbsent(owner, k -> new ArrayList<>()).add(e);
            }
        }
        return new PatchPlan(injectByTarget, byOwner);
    }

    private static String toSlashed(String fqn) {
        return fqn.replace('.', '/');
    }

    /**
     * Single-pass ClassVisitor that applies class-level edits in
     * {@link #visit} and member-level edits in
     * {@link #visitField} / {@link #visitMethod}. Member lookups use
     * pre-built maps keyed by name (fields) and name+descriptor
     * (methods) so the visit hot path is O(1).
     */
    private static final class PatchingClassVisitor extends ClassVisitor {

        private final Set<String> injectedInterfaces;
        private final List<ClassTweaker.Entry> classEntries;
        private final Map<String, List<ClassTweaker.Entry>> fieldEntries;
        private final Map<String, List<ClassTweaker.Entry>> methodEntries;

        PatchingClassVisitor(ClassVisitor downstream, Set<String> injectedInterfaces,
                             List<ClassTweaker.Entry> tweakers) {
            super(Opcodes.ASM9, downstream);
            this.injectedInterfaces = injectedInterfaces;
            this.classEntries = new ArrayList<>();
            this.fieldEntries = new LinkedHashMap<>();
            this.methodEntries = new LinkedHashMap<>();
            for (ClassTweaker.Entry e : tweakers) {
                if (e.target() instanceof ClassTweaker.ClassTarget) {
                    classEntries.add(e);
                } else if (e.target() instanceof ClassTweaker.InterfaceInjectionTarget) {
                    classEntries.add(e);
                } else if (e.target() instanceof ClassTweaker.FieldTarget f) {
                    fieldEntries.computeIfAbsent(f.name(), k -> new ArrayList<>()).add(e);
                } else if (e.target() instanceof ClassTweaker.MethodTarget m) {
                    methodEntries.computeIfAbsent(m.name() + m.desc(), k -> new ArrayList<>()).add(e);
                }
                // EnumExtensionTarget falls off the dispatch intentionally — see class
                // javadoc's "What is NOT modified" section.
            }
        }

        @Override
        public void visit(int version, int access, String name, String signature,
                          String superName, String[] interfaces) {
            int newAccess = applyClassAccessFlagEdits(access);
            String[] newInterfaces = mergeInterfaces(interfaces);
            super.visit(version, newAccess, name, signature, superName, newInterfaces);
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor,
                                       String signature, Object value) {
            int newAccess = applyMemberAccessFlagEdits(access, fieldEntries.get(name), descriptor, true);
            return super.visitField(newAccess, name, descriptor, signature, value);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                         String signature, String[] exceptions) {
            int newAccess = applyMemberAccessFlagEdits(
                    access, methodEntries.get(name + descriptor), descriptor, false);
            return super.visitMethod(newAccess, name, descriptor, signature, exceptions);
        }

        /**
         * Merge {@code @InjectedInterface} entries + {@code inject-interface}
         * directive entries into the class's existing interfaces[].
         * Slashed-form, deduped, preserves order: existing first, then
         * newly-injected (sorted by interface FQN for deterministic output).
         */
        private String[] mergeInterfaces(String[] existing) {
            // Build the union of interfaces to inject — both @InjectedInterface
            // and the class-tweaker `inject-interface` directive feed this.
            Set<String> toInject = new LinkedHashSet<>(injectedInterfaces);
            for (ClassTweaker.Entry entry : classEntries) {
                if (entry.target() instanceof ClassTweaker.InterfaceInjectionTarget i) {
                    toInject.add(i.interfaceClass());
                }
            }
            if (toInject.isEmpty()) {
                return existing;
            }

            Set<String> result = new LinkedHashSet<>();
            if (existing != null) {
                for (String iface : existing) {
                    result.add(iface);
                }
            }
            // Add in sorted order so the JAR's bytewise output is stable
            // across runs (the source @InjectedInterface scan is deterministic
            // already, but defense-in-depth helps cacheability).
            List<String> sortedNew = new ArrayList<>(toInject);
            sortedNew.sort(String::compareTo);
            result.addAll(sortedNew);
            return result.toArray(new String[0]);
        }

        private int applyClassAccessFlagEdits(int access) {
            int result = access;
            for (ClassTweaker.Entry e : classEntries) {
                switch (e.directive()) {
                    case ACCESSIBLE -> result = widenToPublic(result);
                    case EXTENDABLE -> result = stripFinal(result);
                    // INJECT_INTERFACE: handled in mergeInterfaces.
                    // MUTABLE / EXTEND_ENUM: never appear with a ClassTarget (the
                    // ClassTweaker.Entry constructor enforces directive ↔ target
                    // compatibility), so no case needed.
                    default -> {
                    }
                }
            }
            return result;
        }

        private int applyMemberAccessFlagEdits(int access, List<ClassTweaker.Entry> entries,
                                                String descriptor, boolean isField) {
            if (entries == null || entries.isEmpty()) {
                return access;
            }
            int result = access;
            for (ClassTweaker.Entry e : entries) {
                // Descriptor must match too — field/method overloads need name+desc dispatch.
                String entryDesc = isField
                        ? ((ClassTweaker.FieldTarget) e.target()).desc()
                        : ((ClassTweaker.MethodTarget) e.target()).desc();
                if (!entryDesc.equals(descriptor)) {
                    continue;
                }
                switch (e.directive()) {
                    case ACCESSIBLE -> result = widenToPublic(result);
                    case EXTENDABLE, MUTABLE -> result = stripFinal(result);
                    default -> {
                    }
                }
            }
            return result;
        }
    }

    /**
     * Strip the visibility bits ({@code ACC_PRIVATE}, {@code ACC_PROTECTED})
     * and set {@code ACC_PUBLIC}. Operates on a single set of bits so
     * the operation is idempotent — already-public input passes through.
     */
    static int widenToPublic(int access) {
        return (access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED)) | Opcodes.ACC_PUBLIC;
    }

    /** Strip {@code ACC_FINAL}. Idempotent on already-non-final input. */
    static int stripFinal(int access) {
        return access & ~Opcodes.ACC_FINAL;
    }
}
