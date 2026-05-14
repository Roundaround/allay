package me.roundaround.allay.access;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Parsed Fabric AccessWidener (SPEC §5.17.1). Pure data — parsing lives
 * in {@link AccessWidenerParser}, emission in {@link AccessWidenerWriter}
 * (verbatim AW output) and {@link AccessTransformerWriter} (AT output
 * per SPEC §5.17.2).
 *
 * <p>Two entries are considered "the same" when they share an
 * {@link Access} keyword and a {@link Target}. {@link #union(Collection)}
 * dedupes by that key and OR-merges the {@code transitive} flag (any
 * source with transitive=true wins) so a stricter library entry never
 * downgrades a consumer's transitive declaration.
 *
 * @param version   Format version (1 or 2). v1 lacks {@link Access#MUTABLE}
 *                  and the {@code transitive-} prefix; v2 adds both.
 * @param namespace Mapping namespace. Allay only accepts {@code "named"}
 *                  per SPEC §1.2 (no remap step, so authored references
 *                  must already be Mojang-named).
 * @param entries   Widening directives in source order. Duplicates are
 *                  permitted at the type level so the parser can preserve
 *                  source layout; {@link #union(Collection)} is the
 *                  canonical dedupe path.
 */
public record AccessWidener(int version, String namespace, List<Entry> entries) {

    public AccessWidener {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(entries, "entries");
        if (version != 1 && version != 2) {
            throw new IllegalArgumentException("Unsupported AccessWidener version " + version
                    + " — Allay accepts 1 or 2.");
        }
        entries = List.copyOf(entries);
    }

    /** AW source directive keyword. */
    public enum Access { ACCESSIBLE, EXTENDABLE, MUTABLE }

    /** Target kind. Determines the trailing-token shape in the AW source. */
    public sealed interface Target permits ClassTarget, FieldTarget, MethodTarget {
        /**
         * The owning class (slashes-internal-name). For {@link ClassTarget}
         * this is the class itself; for field / method targets it's the
         * declaring class.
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
     * One widening directive — e.g. {@code accessible class net/example/Foo}
     * or {@code transitive-mutable field net/example/Foo bar I}. The
     * {@code accessible} / {@code extendable} / {@code mutable} flags are
     * orthogonal on the same target, so a class that's both accessible
     * AND extendable is represented as two separate entries.
     */
    public record Entry(Access access, boolean transitive, Target target) {
        public Entry {
            Objects.requireNonNull(access, "access");
            Objects.requireNonNull(target, "target");
            validateCombination(access, target);
        }

        /**
         * Enforce the AW spec's directive ↔ target compatibility rules.
         * Fields use {@code mutable} to strip final; classes and methods use
         * {@code extendable}. {@code accessible} is valid on every target.
         */
        private static void validateCombination(Access access, Target target) {
            switch (access) {
                case ACCESSIBLE -> {
                    // Allowed on every target kind.
                }
                case EXTENDABLE -> {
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
            }
        }
    }

    /**
     * Merge multiple AccessWideners into one. Inputs must share a
     * namespace (mismatch is a hard error — Allay only accepts
     * {@code "named"} anyway, but a future loosening would need an
     * explicit decision). The merged version is the max across inputs
     * (v1 features stay a strict subset of v2 in the AW format, so v1 +
     * v2 = v2 is safe).
     *
     * <p>Entries with the same {@code (access, target)} key are
     * collapsed; the merged entry is transitive if ANY input declared
     * it transitively. Iteration order: inputs in given order, entries
     * in source order, with the first occurrence's position preserved.
     */
    public static AccessWidener union(Collection<AccessWidener> sources) {
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("union(): no sources to merge");
        }
        AccessWidener first = sources.iterator().next();
        String namespace = first.namespace();
        int maxVersion = 1;
        // Insertion-order map keyed by canonical entry key.
        Map<String, Entry> merged = new LinkedHashMap<>();
        for (AccessWidener source : sources) {
            if (!namespace.equals(source.namespace())) {
                throw new IllegalArgumentException(
                        "Cannot merge AccessWideners with different namespaces: '"
                                + namespace + "' vs '" + source.namespace() + "'.");
            }
            maxVersion = Math.max(maxVersion, source.version());
            for (Entry entry : source.entries()) {
                String key = canonicalKey(entry);
                Entry prior = merged.get(key);
                if (prior == null) {
                    merged.put(key, entry);
                } else if (entry.transitive() && !prior.transitive()) {
                    // Promote to transitive — any source declaring it
                    // transitively makes the merged entry transitive.
                    merged.put(key, new Entry(prior.access(), true, prior.target()));
                }
            }
        }
        return new AccessWidener(maxVersion, namespace, new ArrayList<>(merged.values()));
    }

    /**
     * Canonical dedupe key for an entry: {@code <access>|<targetKind>|<target-details>}.
     * Used by {@link #union(Collection)} and could be reused by callers
     * that want set-style operations over an entry list.
     */
    public static String canonicalKey(Entry entry) {
        Target t = entry.target();
        if (t instanceof ClassTarget c) {
            return entry.access().name() + "|class|" + c.name();
        }
        if (t instanceof FieldTarget f) {
            return entry.access().name() + "|field|"
                    + f.owner() + "|" + f.name() + "|" + f.desc();
        }
        if (t instanceof MethodTarget m) {
            return entry.access().name() + "|method|"
                    + m.owner() + "|" + m.name() + "|" + m.desc();
        }
        throw new IllegalStateException("Unhandled target subtype: " + t.getClass());
    }
}
