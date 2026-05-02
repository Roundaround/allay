package me.roundaround.allay.dsl;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Opt-in modules of the shared RoundaLib library (SPEC §5.4). Each module
 * carries the artifact ID it resolves to and the set of modules it depends
 * on transitively. {@link #expandIds(Set)} closes a requested set under
 * the dependency graph and returns the artifact IDs in declaration order
 * so the resulting dependency list is deterministic and cache-stable.
 *
 * <p>The module list here is intentionally small — Phase 3 only needs the
 * dependency-graph machinery. Phase 11 (library bundling) will extend this
 * enum to cover the full library surface as those modules become real.
 */
public enum LibModule {
    CORE("roundalib-core"),
    GUI("roundalib-gui", CORE);

    private final String artifactId;
    private final LibModule[] dependencies;

    LibModule(String artifactId, LibModule... dependencies) {
        this.artifactId = artifactId;
        this.dependencies = dependencies;
    }

    public String artifactId() {
        return artifactId;
    }

    public Set<LibModule> dependencies() {
        return Set.of(dependencies);
    }

    /**
     * Closes {@code requested} under the transitive dependency graph and
     * returns the artifact IDs in stable iteration order.
     */
    public static Set<String> expandIds(Set<LibModule> requested) {
        return expand(requested).stream()
                .map(LibModule::artifactId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static Set<LibModule> expand(Set<LibModule> requested) {
        Set<LibModule> out = new LinkedHashSet<>();
        for (LibModule module : requested) {
            collectTransitive(module, out);
        }
        return out;
    }

    private static void collectTransitive(LibModule module, Set<LibModule> out) {
        if (out.add(module)) {
            for (LibModule dep : module.dependencies) {
                collectTransitive(dep, out);
            }
        }
    }
}
