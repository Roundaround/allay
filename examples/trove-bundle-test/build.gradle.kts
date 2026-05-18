// Trove TASKS.md Phase 4 / CONTINUATION.md B7 — minimal Fabric consumer
// that bundles Trove via Allay's property-driven libBundle pipeline
// (AL-002). Verifies Allay's per-loader artifact resolution
// (`library_per_loader=true` → trove-fabric-{module}), transitive module
// closure (config-gui pulls config + gui + observables; config pulls
// core), Shadow relocation, lang merge, library FMJ strip, and
// mixin-config rewrite per Allay SPEC §5.4 / §5.5.

plugins {
    id("me.roundaround.allay")
}

// Library identity + version + per-loader switch all live in
// gradle.properties (AL-002 — `library_id`, `library_version`,
// `library_per_loader`). Allay creates the literal `libBundle` Gradle
// configuration at plugin-apply from `library_id` so the consumer's
// `dependencies { "libBundle"(...) }` block below resolves against an
// existing configuration. Module-level dependencies are declared via
// standard Gradle dep declarations; transitive closure over Trove's
// inter-module graph flows from each module's published POM (Trove SPEC
// §3.4).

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

dependencies {
    "libBundle"("me.roundaround:trove-config-gui")
    "libBundle"("me.roundaround:trove-network")
    // Transitive closure (config → core, observables; config-gui → config,
    // gui, observables) flows from each module's published POM per
    // Trove SPEC §3.4.
}
