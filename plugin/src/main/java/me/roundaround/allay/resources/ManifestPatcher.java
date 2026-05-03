package me.roundaround.allay.resources;

/**
 * Per-loader strategy for the mod-manifest patching step (SPEC §5.5
 * step 2). Implementations:
 * <ul>
 *   <li>{@link FabricManifestPatcher} — {@code fabric.mod.json} (JSON via Gson).</li>
 *   <li>NeoForge / Forge / Quilt patchers — TBD; will live alongside this
 *       interface and dispatch from {@code ResourcesConfigurator} on the
 *       active {@code LoaderProfile}.</li>
 * </ul>
 *
 * <p>Pure function: takes the source manifest content + the {@link PatchContext}
 * and returns the patched content as a string. No I/O — the caller writes
 * the result to the configured output path. This keeps the patchers easy
 * to unit-test and lets the orchestrating task own the file lifecycle.
 */
public interface ManifestPatcher {

    /**
     * Apply every step of SPEC §5.5 step 2 to the source manifest and
     * return the patched content.
     *
     * @param sourceContent Original manifest content. May be {@code null}
     *                      or empty when the consumer doesn't ship a
     *                      manifest of their own; the patcher fills in
     *                      defaults.
     * @param context       Bindings + auto-discovered data. See
     *                      {@link PatchContext}.
     * @return Patched manifest content, ready to write.
     */
    String patch(String sourceContent, PatchContext context);
}
