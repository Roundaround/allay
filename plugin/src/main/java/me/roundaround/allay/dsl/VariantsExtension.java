package me.roundaround.allay.dsl;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Declares additional build variants beyond {@code BASE} (SPEC §4.3).
 * Variants whose name is {@code "BASE"}, {@code null}, or blank are
 * silently filtered out — the generator always materializes BASE on its
 * own.
 *
 * <p>Names are kept in declaration order so generated {@code Variant} enum
 * entries stay deterministic across builds.
 */
public abstract class VariantsExtension {

    private final Set<String> names = new LinkedHashSet<>();

    public void create(String... variants) {
        for (String name : variants) {
            if (name == null || name.isBlank() || "BASE".equals(name)) {
                continue;
            }
            names.add(name);
        }
    }

    public void clear() {
        names.clear();
    }

    public Set<String> getNames() {
        // Set.copyOf does not preserve LinkedHashSet iteration order; wrap a
        // defensive LinkedHashSet copy so declaration order is guaranteed.
        return Collections.unmodifiableSet(new LinkedHashSet<>(names));
    }

    public boolean hasUserVariants() {
        return !names.isEmpty();
    }
}
