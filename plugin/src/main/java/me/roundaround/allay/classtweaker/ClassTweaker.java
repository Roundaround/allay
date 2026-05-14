package me.roundaround.allay.classtweaker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Parsed Fabric Class Tweaker (SPEC §5.17). Pure data — parsing lives
 * in {@link ClassTweakerParser}, emission in {@link ClassTweakerWriter}
 * (verbatim CT output) and {@link AccessTransformerWriter} (AT output
 * per SPEC §5.17.2 translation table).
 *
 * <p>Class Tweakers extend the legacy Fabric AccessWidener grammar with
 * two structural directives ({@link Directive#INJECT_INTERFACE} and
 * {@link Directive#EXTEND_ENUM}) plus first-class support for the
 * {@code transitive-} prefix. The visibility trio
 * ({@link Directive#ACCESSIBLE} / {@link Directive#EXTENDABLE} /
 * {@link Directive#MUTABLE}) is unchanged.
 *
 * <p>Two entries are considered "the same" when they share a
 * {@link Directive} and a {@link Target}. {@link #union(Collection)}
 * dedupes by that key and OR-merges the {@code transitive} flag.
 *
 * @param version   Format version. v1 is the current Fabric Class
 *                  Tweakers spec; the parser accepts only that.
 * @param namespace Mapping namespace. Allay only accepts
 *                  {@code "official"} per SPEC §5.17.1 — under SPEC §1.2
 *                  the file references the same Mojang names the runtime
 *                  sees, and {@code official} is the Class Tweaker
 *                  convention for that namespace.
 * @param entries   Directives in source order. Duplicates are permitted
 *                  at the type level (the parser preserves source layout);
 *                  {@link #union(Collection)} is the canonical dedupe.
 */
public record ClassTweaker(int version, String namespace, List<Entry> entries) {

    public ClassTweaker {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(entries, "entries");
        if (version != 1) {
            throw new IllegalArgumentException("Unsupported ClassTweaker version " + version
                    + " — Allay accepts 1.");
        }
        entries = List.copyOf(entries);
    }

    /** Source directive keyword. */
    public enum Directive { ACCESSIBLE, EXTENDABLE, MUTABLE, INJECT_INTERFACE, EXTEND_ENUM }

    /** Target shape. Each {@link Directive} accepts a specific subset; see {@link Entry}. */
    public sealed interface Target
            permits ClassTarget, FieldTarget, MethodTarget,
                    InterfaceInjectionTarget, EnumExtensionTarget {
        /**
         * The owning class (slashes-internal-name) — for class targets
         * this is the class itself; for field / method targets it's the
         * declaring class; for the structural directives it's the
         * directive's target class.
         */
        String owner();
    }

    public record ClassTarget(String name) implements Target {
        public ClassTarget {
            Objects.requireNonNull(name, "name");
        }

        @Override
        public String owner() {
            return name;
        }
    }

    public record FieldTarget(String owner, String name, String desc) implements Target {
        public FieldTarget {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(desc, "desc");
        }
    }

    public record MethodTarget(String owner, String name, String desc) implements Target {
        public MethodTarget {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(desc, "desc");
        }
    }

    /**
     * {@code inject-interface <targetClass> <interfaceClass>[<sig>]}.
     * Adds {@code interfaceClass} to {@code targetClass}'s implements
     * list at load time. {@code genericSignature} preserves the
     * angle-bracket bytecode-signature suffix (e.g.
     * {@code <+Ljava/lang/String;>}) — empty string when no generics
     * were declared.
     */
    public record InterfaceInjectionTarget(String targetClass, String interfaceClass, String genericSignature)
            implements Target {
        public InterfaceInjectionTarget {
            Objects.requireNonNull(targetClass, "targetClass");
            Objects.requireNonNull(interfaceClass, "interfaceClass");
            Objects.requireNonNull(genericSignature, "genericSignature");
        }

        @Override
        public String owner() {
            return targetClass;
        }
    }

    /**
     * {@code extend-enum <targetEnum> <CONSTANT_NAME>}. Adds the named
     * constant to {@code targetEnum} at load time. v1 supports only
     * argument-less constants (no constructor parameters); the
     * directive is rejected by the parser if extra tokens appear.
     */
    public record EnumExtensionTarget(String targetEnum, String constantName) implements Target {
        public EnumExtensionTarget {
            Objects.requireNonNull(targetEnum, "targetEnum");
            Objects.requireNonNull(constantName, "constantName");
        }

        @Override
        public String owner() {
            return targetEnum;
        }
    }

    /**
     * One Class Tweaker directive. The {@code accessible} / {@code extendable}
     * / {@code mutable} flags are orthogonal on the same class/field/method
     * target, so a class that's both accessible AND extendable is two
     * entries. {@code inject-interface} and {@code extend-enum} are one
     * entry each.
     */
    public record Entry(Directive directive, boolean transitive, Target target) {
        public Entry {
            Objects.requireNonNull(directive, "directive");
            Objects.requireNonNull(target, "target");
            validateCombination(directive, target);
        }

        /**
         * Enforce the spec's directive ↔ target compatibility rules.
         * Each directive only works with one or more target subtypes —
         * the construction layer is the canonical place to enforce this
         * so programmatic builders (library merge, future DSL) can't
         * smuggle invalid combos through.
         */
        private static void validateCombination(Directive directive, Target target) {
            switch (directive) {
                case ACCESSIBLE -> {
                    requireOneOf("accessible", target,
                            ClassTarget.class, FieldTarget.class, MethodTarget.class);
                }
                case EXTENDABLE -> {
                    requireOneOf("extendable", target,
                            ClassTarget.class, MethodTarget.class);
                    // Explicit message for the common confusion case.
                    if (target instanceof FieldTarget) {
                        throw new IllegalArgumentException(
                                "`extendable` is not valid on a field; fields use `mutable` to strip final.");
                    }
                }
                case MUTABLE -> {
                    if (!(target instanceof FieldTarget)) {
                        throw new IllegalArgumentException(
                                "`mutable` is only valid on a field; classes and methods use `extendable` to strip final.");
                    }
                }
                case INJECT_INTERFACE -> requireOneOf("inject-interface", target, InterfaceInjectionTarget.class);
                case EXTEND_ENUM -> requireOneOf("extend-enum", target, EnumExtensionTarget.class);
            }
        }

        @SafeVarargs
        private static void requireOneOf(String directiveName, Target target, Class<? extends Target>... allowed) {
            for (Class<? extends Target> allowedKind : allowed) {
                if (allowedKind.isInstance(target)) {
                    return;
                }
            }
            throw new IllegalArgumentException("`" + directiveName + "` is not valid on "
                    + target.getClass().getSimpleName() + ".");
        }
    }

    /**
     * Merge multiple Class Tweakers into one. Inputs must share a
     * namespace (mismatch is a hard error — Allay only accepts
     * {@code "official"} anyway). The merged version is the max
     * across inputs.
     *
     * <p>Entries with the same {@code (directive, target)} key are
     * collapsed; the merged entry is transitive if ANY input declared
     * it transitively. Iteration order: inputs in given order, entries
     * in source order, with the first occurrence's position preserved.
     */
    public static ClassTweaker union(Collection<ClassTweaker> sources) {
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("union(): no sources to merge");
        }
        ClassTweaker first = sources.iterator().next();
        String namespace = first.namespace();
        int maxVersion = 1;
        Map<String, Entry> merged = new LinkedHashMap<>();
        for (ClassTweaker source : sources) {
            if (!namespace.equals(source.namespace())) {
                throw new IllegalArgumentException(
                        "Cannot merge ClassTweakers with different namespaces: '"
                                + namespace + "' vs '" + source.namespace() + "'.");
            }
            maxVersion = Math.max(maxVersion, source.version());
            for (Entry entry : source.entries()) {
                String key = canonicalKey(entry);
                Entry prior = merged.get(key);
                if (prior == null) {
                    merged.put(key, entry);
                } else if (entry.transitive() && !prior.transitive()) {
                    merged.put(key, new Entry(prior.directive(), true, prior.target()));
                }
            }
        }
        return new ClassTweaker(maxVersion, namespace, new ArrayList<>(merged.values()));
    }

    /**
     * Canonical dedupe key for an entry. Used by {@link #union(Collection)}
     * and exposed for callers that want set-style operations over an
     * entry list.
     */
    public static String canonicalKey(Entry entry) {
        Target t = entry.target();
        String prefix = entry.directive().name() + "|";
        if (t instanceof ClassTarget c) {
            return prefix + "class|" + c.name();
        }
        if (t instanceof FieldTarget f) {
            return prefix + "field|" + f.owner() + "|" + f.name() + "|" + f.desc();
        }
        if (t instanceof MethodTarget m) {
            return prefix + "method|" + m.owner() + "|" + m.name() + "|" + m.desc();
        }
        if (t instanceof InterfaceInjectionTarget i) {
            // Include the generic signature so different parameterizations
            // of the same interface injection are distinct entries.
            return prefix + "inject|" + i.targetClass() + "|" + i.interfaceClass() + "|" + i.genericSignature();
        }
        if (t instanceof EnumExtensionTarget e) {
            return prefix + "enum|" + e.targetEnum() + "|" + e.constantName();
        }
        throw new IllegalStateException("Unhandled target subtype: " + t.getClass());
    }
}
