package me.roundaround.allay.injections;

import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Per-loader writer that persists resolved injected-interface entries
 * into the source mod manifest (SPEC §5.13). Interface implementations
 * vary by loader because the manifest format does — Fabric uses JSON
 * with the {@code custom.loom:injected_interfaces} key, NeoForge/Forge
 * use TOML with a still-TBD table layout, Quilt uses JSON with
 * {@code quilt_loader.injected_interfaces}.
 *
 * <p>Implementations operate on string content (not files) so they can
 * be unit-tested without filesystem fixtures. The Gradle task does the
 * file I/O around the call.
 */
public interface SourceManifestUpdater {

    /**
     * Apply the resolved {@code interface → targets} entries to the
     * source manifest content and return the new content. When the input
     * map is empty AND the manifest already contains an injected-interfaces
     * entry, that entry is removed (so the source-of-truth in source
     * matches what the build will produce). When both are empty, the
     * input is returned verbatim.
     */
    String update(String sourceContent, TreeMap<String, TreeSet<String>> injections);
}
