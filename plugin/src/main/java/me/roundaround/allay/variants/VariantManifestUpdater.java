package me.roundaround.allay.variants;

/**
 * Per-loader strategy for the variant-time mod-manifest tweaks (SPEC §5.10).
 * After {@link me.roundaround.allay.resources.PopulateModResourcesTask}
 * has produced the canonical manifest at build time, the variant JAR
 * patcher applies a small additional pass: append {@code " ({variant})"}
 * to the display name and inject {@code "Mod variant: {variant}."} into
 * the description right before the auto-added {@code "Built with Allay"}
 * footer.
 *
 * <p>Implementations:
 * <ul>
 *   <li>{@link FabricVariantManifestUpdater} — JSON via Gson; touches root
 *       {@code name} and {@code description} (Fabric and Quilt share the
 *       same field layout at the locations Allay edits).</li>
 *   <li>{@link TomlVariantManifestUpdater} — TOML via night-config;
 *       touches {@code [[mods]][0].displayName} and
 *       {@code [[mods]][0].description}. NeoForge and Forge share the
 *       same TOML schema for these fields.</li>
 * </ul>
 *
 * <p>Pure function: takes the source manifest content + variant name and
 * returns the updated content. No I/O — the caller writes it back to the
 * variant JAR's zip filesystem.
 */
public interface VariantManifestUpdater {
    String update(String sourceContent, String variantName);
}
