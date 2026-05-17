// Sample library project. Demonstrates SPEC §4.5 / §11f library mode:
// `configureForLibrary()` flips the project into "this project IS the
// library" mode, which disables populateModResources, generateConstants,
// generateBundleInfo, and the relocating shadow JAR. The library publishes
// a normal `jar` as its primary artifact.

plugins {
    id("me.roundaround.allay")
}

allay {
    configureForLibrary()

    // The library project still has annotation surfaces — its own consumers
    // would invoke updateInterfaceInjections to populate fabric.mod.json
    // (or the equivalent for NeoForge/Forge). All three sub-toggles are on
    // by default; this sample turns entrypoints off to demonstrate the
    // toggle path.
    annotations {
        entrypoints { enabled = false }
    }
}
