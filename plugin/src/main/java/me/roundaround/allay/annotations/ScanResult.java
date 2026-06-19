package me.roundaround.allay.annotations;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The bytecode scanner's findings for one project + (later) game JAR +
 * library JAR pass. Serialized as JSON to
 * {@code {buildDir}/allay/annotations/out.json} for {@code populateModResources}
 * to consume.
 *
 * <p>Maps preserve insertion order so the rendered JSON is deterministic
 * across builds (cache-friendly, diff-friendly).
 *
 * @param entrypoints       Map of entrypoint type ({@code "main"}, {@code "client"}, …)
 *                          to the list of references that opted in. A type-level
 *                          reference is {@code "fully.qualified.ClassName"}; a method
 *                          or field reference is {@code "ClassName::memberName"}.
 *                          On NeoForge/Forge the scanner additionally folds every
 *                          {@code @Mod}-annotated class FQN into the {@code "main"}
 *                          bucket so {@code processAnnotations}'s reporting reflects
 *                          FML's class-discovery model — see {@link #modAnnotations}
 *                          for the raw, un-folded record.
 * @param mixins            Map of mixin class FQN to its target list + resolved env.
 * @param injectedInterfaces Map of interface FQN to the target classes the
 *                          implementing mixins point at.
 * @param modAnnotations    Map of FML {@code @Mod}-annotated class FQN to the
 *                          {@code value} (modId) declared on the annotation.
 *                          Empty on Fabric (the {@code @Mod} types aren't on the
 *                          classpath) and used by the TOML patcher to validate
 *                          that exactly one {@code @Mod} class exists and its
 *                          value matches the configured {@code mod_id}.
 * @param datagenProviders  FQNs of classes marked with {@code @DataGen}, in
 *                          scan order. Handed to the loader-neutral
 *                          {@code runData} launcher's {@code --providers} arg;
 *                          NEVER written to the mod manifest (the patchers
 *                          deliberately ignore this field). Empty when the
 *                          consumer declares no data-generation providers.
 * @param clientGameTests   FQNs of classes marked with {@code @ClientGameTest},
 *                          in scan order. Handed to the {@code runClientGameTests}
 *                          launcher; never written to the mod manifest. Empty
 *                          when the consumer declares no client game tests.
 * @param serverGameTests   FQNs of classes marked with {@code @ServerGameTest},
 *                          in scan order. Handed to the {@code runServerGameTests}
 *                          launcher; never written to the mod manifest. Empty
 *                          when the consumer declares no server game tests.
 * @param onlyGameTests     FQNs of game-test classes additionally marked with
 *                          {@code @Only} (a subset of {@code clientGameTests} ∪
 *                          {@code serverGameTests}). When non-empty for a side,
 *                          {@code GameTestConfigurator} focuses that side's run
 *                          on these. Side-agnostic — membership in
 *                          {@code clientGameTests} / {@code serverGameTests}
 *                          determines which run it scopes.
 * @param disabledGameTests FQNs of game-test classes additionally marked with
 *                          {@code @Disabled} (same subset relationship). Dropped
 *                          from the corresponding run unless named explicitly via
 *                          {@code -Pallay.gametest.tests}. {@code @Disabled} wins
 *                          over {@code @Only} on the same class.
 * @param integrationGameTests FQNs of classes marked with {@code @IntegrationGameTest},
 *                          in scan order. Handed to the {@code runIntegrationTests}
 *                          launcher (and kept out of {@code runClientGameTests}); never
 *                          written to the mod manifest. Empty when the consumer declares
 *                          no integration game tests.
 */
public record ScanResult(
        Map<String, List<String>> entrypoints,
        Map<String, MixinInfo> mixins,
        Map<String, List<String>> injectedInterfaces,
        Map<String, String> modAnnotations,
        List<String> datagenProviders,
        List<String> clientGameTests,
        List<String> serverGameTests,
        List<String> onlyGameTests,
        List<String> disabledGameTests,
        List<String> integrationGameTests
) {

    /**
     * 3-arg compatibility constructor. Pre-existing call sites that don't
     * supply {@code modAnnotations} get an empty map — the new field is
     * additive, and only NeoForge/Forge consumers populate it.
     */
    public ScanResult(
            Map<String, List<String>> entrypoints,
            Map<String, MixinInfo> mixins,
            Map<String, List<String>> injectedInterfaces) {
        this(entrypoints, mixins, injectedInterfaces, Map.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    /**
     * 4-arg compatibility constructor. Pre-existing call sites that don't
     * supply {@code datagenProviders} get an empty list — the new field is
     * additive and only populated by the {@code @DataGen} scan path.
     */
    public ScanResult(
            Map<String, List<String>> entrypoints,
            Map<String, MixinInfo> mixins,
            Map<String, List<String>> injectedInterfaces,
            Map<String, String> modAnnotations) {
        this(entrypoints, mixins, injectedInterfaces, modAnnotations,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    /**
     * 5-arg compatibility constructor. Pre-existing call sites that predate the
     * game-test scan ({@link ClassFileScanner#build} and the library merge in
     * {@code ProcessAnnotationsTask}) supply through {@code datagenProviders}
     * and get empty game-test lists — both new fields are additive and only
     * populated by the {@code @ClientGameTest} / {@code @ServerGameTest} scan
     * paths.
     */
    public ScanResult(
            Map<String, List<String>> entrypoints,
            Map<String, MixinInfo> mixins,
            Map<String, List<String>> injectedInterfaces,
            Map<String, String> modAnnotations,
            List<String> datagenProviders) {
        this(entrypoints, mixins, injectedInterfaces, modAnnotations, datagenProviders,
                List.of(), List.of(), List.of(), List.of(), List.of());
    }

    /**
     * 7-arg compatibility constructor. Pre-existing call sites that predate the
     * {@code @Only} / {@code @Disabled} game-test focus/skip markers (the library
     * merge in {@code ProcessAnnotationsTask}) supply through
     * {@code serverGameTests} and get empty focus/skip lists — both new fields are
     * additive and only populated by the {@code @Only} / {@code @Disabled} scan
     * paths, which never apply to the main / library scans this constructor backs.
     */
    public ScanResult(
            Map<String, List<String>> entrypoints,
            Map<String, MixinInfo> mixins,
            Map<String, List<String>> injectedInterfaces,
            Map<String, String> modAnnotations,
            List<String> datagenProviders,
            List<String> clientGameTests,
            List<String> serverGameTests) {
        this(entrypoints, mixins, injectedInterfaces, modAnnotations, datagenProviders,
                clientGameTests, serverGameTests, List.of(), List.of(), List.of());
    }

    /** Resolved per-mixin info. {@code env} is one of {@code "mixins"} (common), {@code "client"}, {@code "server"}. */
    public record MixinInfo(String env, List<String> targets) {
    }

    public static ScanResult empty() {
        return new ScanResult(
                Collections.unmodifiableMap(new LinkedHashMap<>()),
                Collections.unmodifiableMap(new LinkedHashMap<>()),
                Collections.unmodifiableMap(new LinkedHashMap<>()),
                Collections.unmodifiableMap(new LinkedHashMap<>()),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
    }

    /**
     * Returns the union of all classes referenced as mixin targets across
     * every recorded mixin. Used by the game-JAR scanning pass
     * to know which classes need {@code @Environment} lookup.
     */
    public Set<String> allMixinTargets() {
        Set<String> all = new LinkedHashSet<>();
        if (mixins != null) {
            for (MixinInfo info : mixins.values()) {
                all.addAll(info.targets());
            }
        }
        return Collections.unmodifiableSet(all);
    }
}
