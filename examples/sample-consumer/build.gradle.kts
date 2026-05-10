// Sample consumer mod that exercises the broad Allay DSL surface (SPEC §4).
// Demonstrates: variants, the annotations system, mod-hosting platform
// configuration, constants, release metadata. Library-bundling is shown
// in the commented `library { … }` block — uncomment once you've published
// a real library to Maven Local under those coordinates.

plugins {
    id("me.roundaround.allay")
}

allay {
    // -- Library bundling (commented out by default; needs a real library
    //    artifact published to mavenLocal or the Roundaround Maven). To
    //    activate, set `library_id=com.example:samplelib` in this
    //    consumer's gradle.properties — Allay creates the `samplelibBundle`
    //    configuration at plugin-apply from that property — then add
    //    module deps as standard Gradle dep declarations:
    //
    //      dependencies {
    //          "samplelibBundle"("com.example:samplelib-core")
    //      }
    //
    //    The `library.version` below pins the BOM; per-module deps stay
    //    version-less. Transitive closure across modules flows from each
    //    module's published POM.
    // library {
    //     version.set("0.1.0")
    // }

    // Constants generation (SPEC §5.7) — emits {groupId}.{modId-as-dots}.generated.Constants.
    // Always enabled when there are user-declared variants OR explicitly opted in.
    constants {
        put("MAX_ENTITIES", 256)
        put("FEATURE_FLAG", true)
        put("DEBUG_NAMESPACE", "sampleconsumer")
    }

    // Variants (SPEC §5.10) — each declared variant produces a binary + sources
    // JAR alongside the BASE pair. Constants.ACTIVE_VARIANT switches per-variant
    // at JAR-rewrite time.
    variants {
        create("ALPHA", "BETA")
    }

    // Annotation processing (SPEC §5.6) — entrypoint discovery, mixin env
    // resolution, injected-interface tracking. All three are on by default;
    // disable selectively if a project doesn't use one.
    annotations {
        entrypoints { setEnabled(true) }
        mixins { setEnabled(true) }
        injectedInterfaces { setEnabled(true) }
    }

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
