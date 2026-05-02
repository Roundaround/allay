package me.roundaround.allay.dsl;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Shared {@code dependencies { … }} sub-block for every mod-hosting
 * platform (SPEC §4.6 / §4.7). Modrinth uses String IDs/slugs;
 * CurseForge uses numeric project IDs. The four declared relationships
 * are identical across platforms — only the ID type differs — so the
 * collection plumbing lives here and the subclass just fixes {@code T}.
 *
 * <p>IDs are kept in declaration order so generated metadata
 * (Modrinth/CurseForge upload payloads) is deterministic.
 */
public abstract class PlatformDependencies<T> {

    private final Set<T> required = new LinkedHashSet<>();
    private final Set<T> optional = new LinkedHashSet<>();
    private final Set<T> incompatible = new LinkedHashSet<>();
    private final Set<T> embedded = new LinkedHashSet<>();

    public void required(T id) {
        required.add(id);
    }

    public void optional(T id) {
        optional.add(id);
    }

    public void incompatible(T id) {
        incompatible.add(id);
    }

    public void embedded(T id) {
        embedded.add(id);
    }

    public Set<T> getRequired() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(required));
    }

    public Set<T> getOptional() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(optional));
    }

    public Set<T> getIncompatible() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(incompatible));
    }

    public Set<T> getEmbedded() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(embedded));
    }
}
