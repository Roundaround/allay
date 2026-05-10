// Trove TASKS.md Phase 4 / CONTINUATION.md B7 — minimal Fabric consumer
// that bundles Trove via Allay's library{} DSL. Verifies Allay's
// per-loader artifact resolution (perLoader = true → trove-fabric-{module}),
// transitive module closure (config-gui pulls config + gui + observables;
// config pulls core), Shadow relocation, lang merge, library FMJ strip,
// and mixin-config rewrite per Allay SPEC §5.4 / §5.5.

plugins {
    id("me.roundaround.allay")
}

// Library identity is set via the `library_id` property in gradle.properties;
// Allay creates the `troveBundle` Gradle configuration at plugin-apply from
// that property so the consumer's `dependencies { troveBundle(...) }` block
// below resolves against an existing configuration. Module-level
// dependencies are declared via standard Gradle dep declarations; transitive
// closure over Trove's inter-module graph flows from each module's
// published POM (Trove SPEC §3.4).

// Repository selection for the library is the consumer's responsibility —
// Allay does not pin a repo for trove. This example resolves trove from
// Maven Local with an exclusiveContent filter that (a) restricts
// mavenLocal to me.roundaround:trove-* (so it doesn't shadow other
// deps), and (b) prevents other repos from serving those coords (so the
// locally-published version always wins over any cached / remote copy).
repositories {
    exclusiveContent {
        forRepository { mavenLocal() }
        filter { includeModuleByRegex("me\\.roundaround", "trove(-.+)?") }
    }
}

allay {
    library {
        version.set("5.0.0")    // pins me.roundaround:trove-bom:5.0.0+26.1 as
                                //   a platform() on troveBundle, so the deps
                                //   below resolve version-less.
        perLoader.set(true)     // dep-substitution rewrites trove-{module}
                                //   → trove-fabric-{module} at resolution time
                                //   (this consumer is fabric — loader=fabric
                                //   in gradle.properties).
    }
}

dependencies {
    "troveBundle"("me.roundaround:trove-config-gui")
    "troveBundle"("me.roundaround:trove-network")
    // Transitive closure (config → core, observables; config-gui → config,
    // gui, observables) flows from each module's published POM per
    // Trove SPEC §3.4.
}
