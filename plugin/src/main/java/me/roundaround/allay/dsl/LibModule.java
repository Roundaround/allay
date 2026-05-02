package me.roundaround.allay.dsl;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Opt-in modules of the shared RoundaLib library (SPEC §5.4). Each module
 * carries the artifact ID it resolves to, a flag indicating whether it
 * ships any mixins (used to skip mixin-bytecode scanning for modules that
 * have none), and the set of LibModules it depends on transitively.
 *
 * <p>{@link #expandIds(Set)} closes a requested set under the dependency
 * graph and returns the artifact IDs in declaration order so the resulting
 * dependency list is deterministic and cache-stable. The current modules
 * declare no LibModule-level dependencies — Maven's POM machinery handles
 * inter-library transitive resolution at the artifact level — but the
 * mechanism is here so future modules can declare relationships if useful
 * for non-Maven operations.
 *
 * <p>Module list and {@code hasMixins} flags mirror the predecessor
 * project ({@code ../roundalib-gradle/.../LibModule.java}); update both
 * when a new module is added to the library.
 */
public enum LibModule {
    CORE("roundalib", true),
    OBSERVABLES("roundalib-observables", false),
    GUI("roundalib-gui", true),
    CONFIG("roundalib-config", false),
    CONFIG_GUI("roundalib-config-gui", false),
    NETWORK("roundalib-network", false);

    private final String artifactId;
    private final boolean hasMixins;
    private final LibModule[] dependencies;

    LibModule(String artifactId, boolean hasMixins, LibModule... dependencies) {
        this.artifactId = artifactId;
        this.hasMixins = hasMixins;
        this.dependencies = dependencies;
    }

    public String artifactId() {
        return artifactId;
    }

    /**
     * Whether this module's published JAR contains mixins. The annotation
     * scanner uses this to skip mixin-bytecode scanning for modules that
     * have none.
     */
    public boolean hasMixins() {
        return hasMixins;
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
