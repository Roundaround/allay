// Sample consumer mod that exercises the broad Allay DSL surface (SPEC §4).
// Demonstrates: the annotations system, mod-hosting platform configuration,
// constants, release metadata. Library-bundling is property-driven now
// (AL-002 — was a `library { … }` DSL block); see gradle.properties for the
// commented-out `library_id` / `library_version` lines that activate it.

plugins {
    id("me.roundaround.allay")
}

allay {
    // -- Library bundling moved to gradle.properties (AL-002). Set
    //    `library_id=com.example:samplelib` + `library_version=0.1.0` in
    //    gradle.properties to opt in; Allay then creates the literal
    //    `libBundle` Gradle configuration at plugin-apply (was previously
    //    `samplelibBundle`). Add module deps as standard Gradle dep
    //    declarations:
    //
    //      dependencies {
    //          "libBundle"("com.example:samplelib-core")
    //      }
    //
    //    `library_version` pins the BOM; per-module deps stay version-less.
    //    Transitive closure across modules flows from each module's
    //    published POM.

    // Constants generation (SPEC §5.7) — emits {groupId}.{modId-as-dots}.generated.Constants.
    // Enabled implicitly when any value is registered; setEnabled(false) suppresses it.
    constants {
        put("MAX_ENTITIES", 256)
        put("FEATURE_FLAG", true)
        put("DEBUG_NAMESPACE", "sampleconsumer")
    }

    // Annotation processing (SPEC §5.6) — entrypoint discovery, mixin env
    // resolution, injected-interface tracking. All three are on by default;
    // disable selectively if a project doesn't use one (e.g.
    // `annotations { mixins { enabled = false } }`).

    // Mod-hosting platform configuration (SPEC §4.6 / §4.7). Real publishing
    // requires modrinth_token / curseforge_token in gradle.properties; with
    // those missing the publish tasks fail loudly when projectId is set, or
    // skip silently when projectId is unset.
    modrinth {
        projectId.set("REPLACE_WITH_REAL_SLUG_OR_ID")
        dependencies {
            required("fabric-api")
            optional("modmenu")
        }
    }

    curseforge {
        // Leave projectId UNSET (don't call .set(...)) → silent skip per
        // SPEC §5.14. CurseForgeDependencies takes numeric IDs (CurseForge's
        // API doesn't accept slugs in the project-DSL surface; the upload
        // payload's `relations` array DOES use slugs, but Allay strings
        // them in via the dependencies map at task time).
        // dependencies {
        //     required(306612)  // fabric-api numeric project ID
        // }
    }

    // Release metadata (SPEC §4.8). Defaults derived from build state when these
    // aren't set; override here when they need to differ.
    release {
        versionType.set("beta")
        // gameVersions / loaders default to [minecraftVersion] / [activeLoader].
        sourcesJar.set(true)
    }
}
