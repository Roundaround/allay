package me.roundaround.allay.resources;

import me.roundaround.allay.annotations.ScanResult;

import java.util.List;
import java.util.Map;

/**
 * Inputs the per-loader {@link ManifestPatcher}s consume when patching
 * the consumer mod's manifest. Pure data — every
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
 *                            {@code null}. The Fabric patcher fills in
 *                            {@code depends.fabric-api = "*"} when this is non-null
 *                            and the key isn't already present.
 * @param scanResult          Auto-discovered entrypoints, mixin envs, and resolved
 *                            injected interfaces from {@code processAnnotations}.
 * @param mixinConfigFilenames Filenames emitted by {@link MixinConfigGenerator} —
 *                            the patcher adds these as mixin config references in
 *                            the format the active loader expects.
 * @param accessTransformsPath Relative path of the loader-conventional
 *                            visibility-widening file at the output JAR's root
 *                            ({@code {modId}.accesswidener} for Fabric,
 *                            {@code META-INF/accesstransformer.cfg} for
 *                            NeoForge/Forge) — non-null only when the consumer
 *                            authored such a file under {@code src/main/resources/}
 *                            (the task fills in null when there's nothing to
 *                            declare). Patchers use this to emit the per-loader
 *                            manifest hook. Null in library
 *                            mode (the task itself doesn't run there) and when
 *                            the consumer doesn't ship a widening file.
 * @param description         DSL-supplied mod description from
 *                            {@code allay.description}. Patchers use it as the
 *                            seed for the manifest's description field when the
 *                            consumer's authored manifest doesn't already carry
 *                            one (an authored description always wins). Null
 *                            when the DSL value is unset; treat the same as an
 *                            empty string.
 * @param authors             DSL-supplied mod authors from
 *                            {@code allay.authors}. Fabric emits as a JSON array;
 *                            NeoForge / Forge join with {@code ", "} (their
 *                            schemas use a single string). Empty / null when
 *                            unset.
 * @param repository          DSL-supplied source-repository URL from
 *                            {@code allay.repository}. Fabric writes it under
 *                            {@code contact.sources}; NeoForge / Forge write it
 *                            as {@code [[mods]].sourceURL}. Null when unset.
 * @param homepage            DSL-supplied project homepage URL. Fabric writes
 *                            it under {@code contact.homepage}; NeoForge / Forge
 *                            write it as {@code [[mods]].displayURL}. Null when unset.
 * @param issues              DSL-supplied issue tracker URL. Fabric writes it
 *                            under {@code contact.issues}; NeoForge / Forge write
 *                            it as top-level {@code issueTrackerURL}. Null when unset.
 * @param icon                DSL-supplied icon path. Fabric writes it as
 *                            {@code icon}, NeoForge as {@code [[mods]].iconFile}
 *                            (the per-row mod-list icon its 26.2+ screen renders;
 *                            Forge has no such key and gets none). Also the
 *                            fallback for {@code logoFile}
 *                            on NeoForge / Forge. Null when unset (patchers default
 *                            to {@code assets/${modId}/icon.png}).
 * @param logoFile            DSL-supplied logo path for the NeoForge / Forge mod
 *                            list ({@code [[mods]].logoFile}). Falls back to
 *                            {@code icon} when null.
 * @param requiredSide        DSL-supplied side that needs the mod in multiplayer
 *                            ({@code both} / {@code server} / {@code client}).
 *                            Forge writes it as {@code [[mods]].displayTest}.
 *                            Null when unset (same as {@code both}).
 * @param libraryEntrypoints  Entrypoint FQNs extracted from each libBundle
 *                            JAR's loader manifest, keyed by Fabric-style
 *                            entrypoint type ({@code main}, {@code client},
 *                            {@code server}, {@code preLaunch}, {@code modmenu},
 *                            ...). shadowJar shades libBundle deps into the
 *                            consumer jar, so the loader sees only the
 *                            consumer's manifest; folding these FQNs in is
 *                            what bootstraps each library's initialization
 *                            (e.g. Trove's {@code TroveFabricEntrypoint}).
 *                            Fabric only; NeoForge / Forge don't have
 *                            entrypoint-map manifests.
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
        String accessTransformsPath,
        String license,
        String displayName,
        String description,
        List<String> authors,
        String repository,
        String homepage,
        String issues,
        String icon,
        String logoFile,
        String requiredSide,
        Map<String, List<String>> libraryEntrypoints
) {
    /**
     * Back-compat constructor for callers (chiefly the per-patcher unit
     * tests) that pre-date the {@code libraryEntrypoints} field. Defaults
     * the new field to an empty map so existing test fixtures don't need
     * a per-test update.
     */
    public PatchContext(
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
            String accessTransformsPath,
            String description,
            List<String> authors,
            String repository
    ) {
        this(groupId, modId, modVersion, fullVersion, minecraftVersion, loaderVersion,
                allayVersion, fabricApiVersion, scanResult, mixinConfigFilenames,
                accessTransformsPath, null, null, description, authors, repository, null, null, null, null, null, Map.of());
    }
}
