package me.roundaround.allay.injections;

import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Per-loader writer that persists resolved injected-interface entries
 * into the source mod manifest (SPEC §5.13). Implementations vary by
 * loader because the manifest format does:
 *
 * <ul>
 *   <li>Fabric / Quilt — the manifest is JSON and the injection map lives
 *       inline under {@code custom.loom:injected_interfaces} (Fabric) or
 *       {@code quilt_loader.injected_interfaces} (Quilt).</li>
 *   <li>NeoForge / Forge — the manifest is TOML and the injection map
 *       lives in a SIDECAR JSON file (e.g.
 *       {@code META-INF/interface_injections.json}) referenced from the
 *       {@code [[mods]]} entry via the {@code interfaceInjections} key.</li>
 * </ul>
 *
 * <p>To accommodate both layouts the updater returns an
 * {@link UpdateResult} carrying both the (possibly-modified) manifest
 * content AND a list of sidecar files to write or delete. The Gradle
 * task then handles all the file I/O around the call.
 *
 * <p>Sidecar paths are RELATIVE TO the resources directory the manifest
 * lives under, so the same updater works for any project layout.
 */
public interface SourceManifestUpdater {

    UpdateResult update(String sourceContent, TreeMap<String, TreeSet<String>> injections);

    /**
     * Result of a {@link #update} call.
     *
     * @param manifestContent The new manifest content, or the input string
     *                        verbatim when there were no manifest-level
     *                        changes (the task uses {@code .equals} on the
     *                        original content to decide whether to write).
     * @param sidecars        Files to write (or delete, when content is
     *                        {@code null}) alongside the manifest. Empty
     *                        when the loader keeps everything inline.
     */
    record UpdateResult(String manifestContent, List<SidecarFile> sidecars) {

        public static UpdateResult inlineOnly(String manifestContent) {
            return new UpdateResult(manifestContent, List.of());
        }
    }

    /**
     * A sidecar file the updater wants the task to write or delete.
     *
     * @param relativePath  Path relative to the resources directory
     *                      (e.g. {@code "META-INF/interface_injections.json"}).
     * @param content       Content to write, or {@code null} to delete the
     *                      file if it exists.
     */
    record SidecarFile(String relativePath, String content) {

        public static SidecarFile write(String relativePath, String content) {
            return new SidecarFile(relativePath, content);
        }

        public static SidecarFile delete(String relativePath) {
            return new SidecarFile(relativePath, null);
        }

        public boolean isDelete() {
            return content == null;
        }
    }
}
