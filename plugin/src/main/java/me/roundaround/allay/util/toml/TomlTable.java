package me.roundaround.allay.util.toml;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mutable, insertion-order-preserving TOML table. Values are stored as
 * Java types:
 *
 * <ul>
 *   <li>{@link String} — basic / literal / multiline TOML strings.</li>
 *   <li>{@link Long} — TOML integer.</li>
 *   <li>{@link Boolean} — TOML boolean.</li>
 *   <li>{@link TomlTable} — nested standard table.</li>
 *   <li>{@link java.util.List} of {@link TomlTable} — nested array of tables ({@code [[name]]}).</li>
 *   <li>{@link java.util.List} of scalars — inline array ({@code key = [...]}).</li>
 * </ul>
 *
 * <p>The two list types are distinguished at render time by element
 * inspection: a homogeneous list of {@link TomlTable} is emitted as an
 * array-of-tables; anything else is emitted as an inline array.
 *
 * <p>Path-based methods walk through nested tables.
 * {@link #get(List)} returning a {@code List<TomlTable>} (the array-
 * of-tables shape) is the documented way to access {@code [[name]]}
 * entries — mirrors the night-config behavior the patcher code grew
 * up against.
 */
public final class TomlTable {

    private final LinkedHashMap<String, Object> entries = new LinkedHashMap<>();

    public TomlTable() {}

    public Object get(String key) {
        return entries.get(key);
    }

    /**
     * Walk a dotted path through nested tables. Returns {@code null} at
     * any missing intermediate level. Empty path returns this table.
     */
    public Object get(List<String> path) {
        if (path == null || path.isEmpty()) {
            return this;
        }
        if (path.size() == 1) {
            return entries.get(path.get(0));
        }
        Object first = entries.get(path.get(0));
        if (first instanceof TomlTable t) {
            return t.get(path.subList(1, path.size()));
        }
        return null;
    }

    public boolean contains(String key) {
        return entries.containsKey(key);
    }

    public boolean contains(List<String> path) {
        return get(path) != null;
    }

    @SuppressWarnings("unchecked")
    public <T> T getOrElse(String key, T defaultValue) {
        Object v = entries.get(key);
        return v == null ? defaultValue : (T) v;
    }

    @SuppressWarnings("unchecked")
    public <T> T getOrElse(List<String> path, T defaultValue) {
        Object v = get(path);
        return v == null ? defaultValue : (T) v;
    }

    public void set(String key, Object value) {
        entries.put(key, value);
    }

    /**
     * Set a leaf value along a path, creating intermediate tables as
     * needed. Path may not be empty; the last segment is the leaf key.
     */
    public void set(List<String> path, Object value) {
        if (path == null || path.isEmpty()) {
            throw new IllegalArgumentException("set path may not be empty");
        }
        if (path.size() == 1) {
            entries.put(path.get(0), value);
            return;
        }
        TomlTable cursor = this;
        for (int i = 0; i < path.size() - 1; i++) {
            String segment = path.get(i);
            Object existing = cursor.entries.get(segment);
            TomlTable next;
            if (existing instanceof TomlTable t) {
                next = t;
            } else {
                next = new TomlTable();
                cursor.entries.put(segment, next);
            }
            cursor = next;
        }
        cursor.entries.put(path.get(path.size() - 1), value);
    }

    public void remove(String key) {
        entries.remove(key);
    }

    public void remove(List<String> path) {
        if (path == null || path.isEmpty()) {
            return;
        }
        if (path.size() == 1) {
            entries.remove(path.get(0));
            return;
        }
        Object parent = get(path.subList(0, path.size() - 1));
        if (parent instanceof TomlTable t) {
            t.entries.remove(path.get(path.size() - 1));
        }
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public Set<String> keys() {
        return Collections.unmodifiableSet(entries.keySet());
    }

    /**
     * Read-only view of the entries in insertion order. The values
     * themselves are still mutable references (callers mutate
     * lists / nested tables through them); only the map view is
     * unmodifiable.
     */
    public Map<String, Object> entries() {
        return Collections.unmodifiableMap(entries);
    }

    /**
     * Convenience: ensure an array-of-tables exists at {@code key} and
     * return its list (creating an empty {@code ArrayList} when absent).
     * The list IS the storage — callers mutate it in place to add /
     * remove entries.
     */
    @SuppressWarnings("unchecked")
    public List<TomlTable> ensureArrayOfTables(String key) {
        Object existing = entries.get(key);
        if (existing instanceof List<?> list) {
            // Trust the call site: a List under an AOT key is always List<TomlTable>.
            return (List<TomlTable>) existing;
        }
        List<TomlTable> created = new ArrayList<>();
        entries.put(key, created);
        return created;
    }
}
