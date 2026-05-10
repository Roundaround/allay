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
// that property (so the consumer's `dependencies { troveBundle(...) }` block
// — once the legacy modules path is fully retired — resolves against an
// existing configuration). For now, the legacy `modules`/`moduleDependencies`
// fields still populate the configuration; A5 in the redesign will retire
// them in favor of standard Gradle dep declarations.

// Repository selection for the library is the consumer's responsibility —
// Allay does not pin a repo for trove. This example resolves trove from
// Maven Local with an exclusiveContent filter that (a) restricts
// mavenLocal to me.roundaround:trove-* (so it doesn't shadow other
// deps), and (b) prevents other repos from serving those coords (so the
// locally-published version always wins over any cached / remote copy).
// Same shape Allay's retired `library.local = true` flag used to
// register internally.
repositories {
    exclusiveContent {
        forRepository { mavenLocal() }
        filter { includeModuleByRegex("me\\.roundaround", "trove(-.+)?") }
    }
}

allay {
    library {
        version.set("5.0.0")
        perLoader.set(true)
        modules.set(setOf("config-gui", "network"))
        // SPEC §3.4 dep graph — declared as data so Allay closes the
        // requested set transitively (legacy path).
        moduleDependencies.set(mapOf(
            "config-gui"  to setOf("config", "gui", "observables"),
            "config"      to setOf("core", "observables"),
            "core"        to emptySet(),
            "gui"         to emptySet(),
            "network"     to emptySet(),
            "observables" to emptySet(),
        ))
    }
}
