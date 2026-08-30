// A minimal consumer whose only job is to be built once per (Minecraft
// version × loader) cell and have `allayVerifyDerivedVersions` check what
// came out. Every version-coupled property arrives via -P; nothing about
// a particular Minecraft release is written down anywhere in here.
//
//   gradle build allayVerifyDerivedVersions \
//     -Pminecraft_version=26.2 -Ploader=neoforge -Ploader_version=26.2.0.6-beta

plugins {
    id("me.roundaround.allay")
}

// One project, three loaders. The loader-specific half is only ever the
// mod-entry class — @Mod on NeoForge / Forge, @Entrypoint on Fabric —
// because each loader spells it with its own annotation. Everything the
// verify task actually inspects (lang merge, mixin config, manifest,
// pack.mcmeta) comes from src/main, which stays loader-agnostic.
val loaderId = providers.gradleProperty("loader").getOrElse("fabric")

sourceSets.main {
    java.srcDir("src/$loaderId/java")
}

allay {
    // A description exercises the manifest patcher's description path and
    // gives pack.mcmeta a non-fallback value to carry.
    description.set("Allay compatibility canary — built across every supported Minecraft version.")
    license.set("MIT")
}
