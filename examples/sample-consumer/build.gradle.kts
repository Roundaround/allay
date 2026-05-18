// Sample consumer mod that exercises the broad Allay DSL surface.
// Demonstrates: the annotations system, mod-hosting platform configuration,
// constants, release metadata. Library bundling is consumer-driven through
// standard Gradle dependency declarations on the `libBundle` configuration
// — see the commented `dependencies { "libBundle"(...) }` block below.

plugins {
    id("me.roundaround.allay")
}

allay {
    // Constants generation — emits {groupId}.{modId-as-dots}.generated.Constants.
    // Enabled implicitly when any value is registered; setEnabled(false) suppresses it.
    constants {
        put("MAX_ENTITIES", 256)
        put("FEATURE_FLAG", true)
        put("DEBUG_NAMESPACE", "sampleconsumer")
    }

    // Annotation processing — entrypoint discovery, mixin env resolution,
    // injected-interface tracking. All three are on by default; disable
    // selectively if a project doesn't use one (e.g.
    // `annotations { mixins { enabled = false } }`).

    // Mod-hosting platform configuration. Real publishing requires
    // modrinth_token / curseforge_token in gradle.properties; with those
    // missing the publish tasks fail loudly when projectId is set, or
    // skip silently when projectId is unset.
    modrinth {
        projectId.set("REPLACE_WITH_REAL_SLUG_OR_ID")
        dependencies {
            required("fabric-api")
            optional("modmenu")
        }
    }

    curseforge {
        // Leave projectId UNSET (don't call .set(...)) → silent skip.
        // CurseForgeDependencies takes numeric IDs (CurseForge's API
        // doesn't accept slugs in the project-DSL surface).
        // dependencies {
        //     required(306612)  // fabric-api numeric project ID
        // }
    }

    // Release metadata. Defaults derived from build state when these aren't
    // set; override here when they need to differ.
    release {
        versionType.set("beta")
        // gameVersions / loaders default to [minecraftVersion] / [activeLoader].
        sourcesJar.set(true)
    }
}

// Library bundling lives here — uncomment once you've published the
// `sample-library` example to your Maven Local. The plugin always creates
// `libBundle`; any deps you declare on it get folded into the consumer
// JAR via Shadow relocation + per-library asset / lang / mixin /
// class-tweaker handling.
//
// dependencies {
//     "libBundle"("com.example:samplelib:0.1.0")
// }
