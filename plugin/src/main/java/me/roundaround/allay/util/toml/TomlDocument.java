package me.roundaround.allay.util.toml;

import java.util.List;
import java.util.Map;

/**
 * Mod-manifest-grade TOML document, replacing Allay's earlier dependency
 * on {@code night-config}. Designed for the {@code neoforge.mods.toml}
 * and {@code mods.toml} subset:
 *
 * <ul>
 *   <li>Top-level scalar entries.</li>
 *   <li>Standard tables ({@code [name]}) and array-of-tables ({@code [[name]]}).</li>
 *   <li>All four TOML string flavors (basic, literal, multiline basic,
 *       multiline literal), integers, booleans, inline arrays of
 *       scalars, dotted keys / sections.</li>
 * </ul>
 *
 * <p>The public surface intentionally mirrors what {@code TomlManifestPatcher}
 * and {@code TomlSourceManifestUpdater} previously called on night-config's
 * {@code CommentedConfig} — {@link #get(String)}, {@link #set(String, Object)},
 * {@link #contains(String)}, {@link #getOrElse(String, Object)}, plus dotted-
 * path variants — so the refactor is a swap-in rather than a redesign.
 *
 * <p>The writer preserves <strong>insertion order</strong>, which is the
 * property AL-029 was opened against (night-config wrote keys in
 * alphabetical / arbitrary order, reformatting hand-authored files
 * on every patch). The writer does NOT preserve comments or original
 * indentation — manifest files Allay patches are machine-managed
 * after the first run, so trivia fidelity is best-effort.
 */
public final class TomlDocument {

    private final TomlTable root;

    private TomlDocument(TomlTable root) {
        this.root = root;
    }

    public static TomlDocument empty() {
        return new TomlDocument(new TomlTable());
    }

    public static TomlDocument parse(String source) {
        return new TomlDocument(TomlParser.parse(source));
    }

    /** Backing root table — useful when callers need a {@link TomlTable} reference directly. */
    public TomlTable root() {
        return root;
    }

    // ---- query (delegates to the root table) ----

    public Object get(String key) {
        return root.get(key);
    }

    public Object get(List<String> path) {
        return root.get(path);
    }

    public boolean contains(String key) {
        return root.contains(key);
    }

    public boolean contains(List<String> path) {
        return root.contains(path);
    }

    public <T> T getOrElse(String key, T defaultValue) {
        return root.getOrElse(key, defaultValue);
    }

    public <T> T getOrElse(List<String> path, T defaultValue) {
        return root.getOrElse(path, defaultValue);
    }

    // ---- mutate ----

    public void set(String key, Object value) {
        root.set(key, value);
    }

    public void set(List<String> path, Object value) {
        root.set(path, value);
    }

    public void remove(String key) {
        root.remove(key);
    }

    public void remove(List<String> path) {
        root.remove(path);
    }

    /** Read-only view of the root entries. See {@link TomlTable#entries()}. */
    public Map<String, Object> entries() {
        return root.entries();
    }

    // ---- render ----

    public String render() {
        return TomlWriter.write(root);
    }

    /** Convenience: create a new empty {@link TomlTable}. */
    public static TomlTable newTable() {
        return new TomlTable();
    }
}
