package me.roundaround.allay.resources;

import me.roundaround.allay.annotations.ScanResult;

import java.util.List;

/**
 * Inputs the per-loader {@link ManifestPatcher}s consume when patching
 * the consumer mod's manifest (SPEC §5.5 step 2). Pure data — every
 * field is immutable so the same context can be reused across patcher
 * implementations or unit tests.
 *
 * @param groupId             Consumer mod group (e.g. {@code com.example}).
 * @param modId               Consumer mod id (e.g. {@code mymod}). Used as the asset
 *                            namespace, manifest id default, lang token binding.
 * @param modVersion          Mod version without game-version suffix (e.g. {@code 0.1.0}).
 * @param fullVersion         {@code {modVersion}+{minecraftVersion}}.
 * @param minecraftVersion    Targeted game version (e.g. {@code 26.1}).
 * @param loaderVersion       The active loader's version
 *                            ({@code loader_version} property). Used by the TOML
 *                            patchers (NeoForge/Forge) to fill in the loader
 *                            dependency's {@code versionRange}.
 * @param allayVersion        Plugin's own version, used in the description footer.
 * @param fabricApiVersion    Value of {@code fabric_version} property if set, else
 *                            {@code null}. The Fabric/Quilt patchers fill in
 *                            {@code depends.fabric-api = "*"} when this is non-null
 *                            and the key isn't already present.
 * @param scanResult          Auto-discovered entrypoints, mixin envs, and resolved
 *                            injected interfaces from {@code processAnnotations}.
 * @param mixinConfigFilenames Filenames emitted by {@link MixinConfigGenerator} —
 *                            the patcher adds these as mixin config references in
 *                            the format the active loader expects.
 * @param accessTransformsPath Relative path of the loader-conventional
 *                            visibility-widening file at the output JAR's root
 *                            ({@code {modId}.accesswidener} for Fabric/Quilt,
 *                            {@code META-INF/accesstransformer.cfg} for
 *                            NeoForge/Forge) — non-null only when the consumer
 *                            authored such a file under {@code src/main/resources/}
 *                            (the task fills in null when there's nothing to
 *                            declare). Patchers use this to emit the per-loader
 *                            manifest hook per SPEC §5.17 step 3. Null in library
 *                            mode (the task itself doesn't run there) and when
 *                            the consumer doesn't ship a widening file.
 */
public record PatchContext(
        String groupId,
        String modId,
        String modVersion,
        String fullVersion,
        String minecraftVersion,
        String loaderVersion,
        String allayVersion,
        String fabricApiVersion,
        ScanResult scanResult,
        List<String> mixinConfigFilenames,
        String accessTransformsPath
) {
}
