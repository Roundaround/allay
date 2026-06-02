// Minimal Fabric consumer that bundles Trove via Allay's `libBundle`
// configuration. Exercises Allay's transitive module closure
// (config-gui pulls config + gui + observables; config pulls core),
// Shadow relocation, lang merge, library FMJ strip, and mixin-config
// rewrite per the library-bundling contract.
//
// Loader axis: Trove publishes per-loader artifacts
// (trove-fabric-config-gui, etc.). With no perLoader substitution rule
// in Allay's plugin, the consumer spells out the loader-axis coord
// directly. That's the right shape for a multi-loader consumer too:
// each loader subproject's build.gradle.kts declares its own per-loader
// deps.

plugins {
    id("me.roundaround.allay")
}

// Repository selection is the consumer's responsibility. exclusiveContent
// restricts mavenLocal to me.roundaround:trove-* (so it doesn't shadow
// other deps) and prevents other repos from serving those coords (so
// the locally-published version always wins). Trove 1.0.0 must be
// present in Maven Local for the bundle to resolve — see ../trove.
repositories {
    exclusiveContent {
        forRepository { mavenLocal() }
        filter { includeModuleByRegex("me\\.roundaround", "trove(-.+)?") }
    }
}

dependencies {
    // BOM platform pin — every artifact in `trove-bom:1.0.0+26.1`'s
    // <dependencyManagement> resolves at the matching version, so the
    // module deps below stay version-less.
    "libBundle"(platform("me.roundaround:trove-bom:1.0.0+26.1"))
    "libBundle"("me.roundaround:trove-fabric-config-gui")
    "libBundle"("me.roundaround:trove-fabric-network")
    // Transitive closure (config → core, observables; config-gui →
    // config, gui, observables) flows from each module's published POM.
}
