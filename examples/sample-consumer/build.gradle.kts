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
        // For a multi-MC release, declare the span — it drives both the platform
        // game_versions and the "… for 26.1-26.1.2 …" version title:
        //   minecraftVersions("26.1".."26.1.2")
        // Changelog, highest precedence first:
        //   changelog("Fixed X", "Added Y")                 // inline bullets
        //   changelogFile.set(file("CHANGELOG-1.2.0.md"))   // one explicit file
        //   changelogDir.set(file("changelogs"))            // picks changelogs/{mod_version}.md
        sourcesJar.set(true)             // sources JAR with the Maven publication (publishLocal)
        // uploadSourcesJar.set(true)    // opt-in: ALSO attach sources to Modrinth/CF (default off)
    }
}

// Resolve the published Trove artifacts (trove-bom / trove-datagen) from
// Maven Local. Allay registers its own repositories (with an
// exclusive-content carve-out for the Allay plugin artifact only), so the
// consumer adds Maven Local here for the Trove libraries it bundles.
repositories {
    mavenLocal()
}

// Library bundling — exercises the datagen feature end-to-end. trove-datagen
// ships the loader-neutral AllayDataGenerator / AllayLanguageProvider surface
// that the runData launcher invokes; the trove-bom pins its version. Any deps
// declared on `libBundle` are folded into the consumer JAR via Shadow
// relocation + per-library asset / lang / mixin / class-tweaker handling, and
// land on the runData classpath (unrelocated) so the launcher can construct
// each @DataGen provider.
dependencies {
    "libBundle"(platform("me.roundaround:trove-bom:1.0.0+26.1"))
    "libBundle"("me.roundaround:trove-datagen")
}
