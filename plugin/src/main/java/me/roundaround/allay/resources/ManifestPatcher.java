package me.roundaround.allay.resources;

import java.util.List;

/**
 * Per-loader strategy for the mod-manifest patching step (SPEC §5.5
 * step 2). Implementations:
 * <ul>
 *   <li>{@link FabricManifestPatcher} — {@code fabric.mod.json} (JSON via Gson).</li>
 *   <li>{@link TomlManifestPatcher} — NeoForge ({@code META-INF/neoforge.mods.toml})
 *       and Forge ({@code META-INF/mods.toml}); both use TOML via the in-house
 *       {@link me.roundaround.allay.util.toml.TomlDocument} (AL-029) and
 *       share the same patcher parameterized by loader id.</li>
 * </ul>
 *
 * <p>Returns a {@link PatchResult} carrying the patched manifest plus an
 * optional list of sidecar files (NeoForge/Forge ship the interface
 * injection map as a separate JSON file referenced from the TOML
 * manifest, paralleling the same shape
 * {@link me.roundaround.allay.injections.SourceManifestUpdater} uses).
 * Patchers do no I/O themselves — the orchestrating task owns the file
 * lifecycle.
 */
public interface ManifestPatcher {

    /**
     * Apply every step of SPEC §5.5 step 2 to the source manifest and
     * return the patched content + any sidecar files.
     *
     * @param sourceContent Original manifest content. May be {@code null}
     *                      or empty when the consumer doesn't ship a
     *                      manifest of their own; the patcher fills in
     *                      defaults.
     * @param context       Bindings + auto-discovered data. See
     *                      {@link PatchContext}.
     * @return Patched manifest content + any sidecar files.
     */
    PatchResult patch(String sourceContent, PatchContext context);

    /**
     * Result of a {@link #patch} call.
     *
     * @param manifestContent The patched manifest content.
     * @param sidecars        Files to write alongside the manifest. Paths are
     *                        relative to the populate output directory's root
     *                        (i.e. the same root the manifest lands at).
     */
    record PatchResult(String manifestContent, List<SidecarFile> sidecars) {

        public static PatchResult inlineOnly(String manifestContent) {
            return new PatchResult(manifestContent, List.of());
        }
    }

    /**
     * A sidecar file the patcher wants the task to write alongside the
     * manifest. Patcher-side sidecars are write-only (unlike the
     * source-manifest updater's, which can also delete) — populate
     * always re-renders into a fresh output dir, so deletion isn't
     * meaningful.
     *
     * @param relativePath Path relative to the output directory's root.
     * @param content      Content to write.
     */
    record SidecarFile(String relativePath, String content) {
    }
}
