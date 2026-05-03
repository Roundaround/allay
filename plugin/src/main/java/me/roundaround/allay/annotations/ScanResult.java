package me.roundaround.allay.annotations;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The bytecode scanner's findings for one project + (later) game JAR +
 * library JAR pass (SPEC §5.6). Serialized as JSON to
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
 * @param mixins            Map of mixin class FQN to its target list + resolved env.
 * @param injectedInterfaces Map of interface FQN to the target classes the
 *                          implementing mixins point at.
 */
public record ScanResult(
        Map<String, List<String>> entrypoints,
        Map<String, MixinInfo> mixins,
        Map<String, List<String>> injectedInterfaces
) {

    /** Resolved per-mixin info. {@code env} is one of {@code "mixins"} (common), {@code "client"}, {@code "server"}. */
    public record MixinInfo(String env, List<String> targets) {
    }

    public static ScanResult empty() {
        return new ScanResult(
                Collections.unmodifiableMap(new LinkedHashMap<>()),
                Collections.unmodifiableMap(new LinkedHashMap<>()),
                Collections.unmodifiableMap(new LinkedHashMap<>()));
    }

    /**
     * Returns the union of all classes referenced as mixin targets across
     * every recorded mixin. Used by the game-JAR scanning pass (Phase 8b)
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
