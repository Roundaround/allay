// Quilt-only counterpart to ../sample-consumer (AL-028). Exercises the
// Quilt code paths end-to-end: QuiltManifestPatcher (quilt.mod.json),
// QuiltSourceManifestUpdater (quilt_loader.injected_interfaces in the
// source manifest), Quilt run-config layout (KnotClient / KnotServer),
// and the Quilted Fabric API dependency wiring when `fabric_version` is
// set.

plugins {
    id("me.roundaround.allay")
}

allay {
    // Constants generation (SPEC §5.7) — emits {groupId}.{modId-as-dots}.generated.Constants.
    constants {
        put("MAX_ENTITIES", 256)
        put("FEATURE_FLAG", true)
        put("DEBUG_NAMESPACE", "samplequiltconsumer")
    }

    // Annotation processing (SPEC §5.6) — entrypoint discovery, mixin env
    // resolution, injected-interface tracking. All three are on by default.

    // Mod-hosting platform configuration (SPEC §4.6 / §4.7). Real publishing
    // requires modrinth_token / curseforge_token in gradle.properties; with
    // those missing the publish tasks fail loudly when projectId is set, or
    // skip silently when projectId is unset.
    modrinth {
        projectId.set("REPLACE_WITH_REAL_SLUG_OR_ID")
        dependencies {
            // Quilted Fabric API ships the Quilt-side equivalents of
            // fabric-api modules; the patcher writes `quilted_fabric_api`
            // into quilt_loader.depends when `fabric_version` is set.
            required("qsl")
        }
    }

    curseforge {
        // Leave projectId UNSET → silent skip per SPEC §5.14.
    }

    // Release metadata (SPEC §4.8).
    release {
        versionType.set("beta")
        sourcesJar.set(true)
    }
}
