// Standalone Gradle build — pulls the Allay plugin from Maven Local. Run
// `./gradlew :plugin:publishToMavenLocal` from the repo root before invoking
// this build, or set `allay_plugin_maven_local=false` to use the published
// release coordinates.

pluginManagement {
    repositories {
        // Local Maven first so an in-development plugin overrides the release.
        mavenLocal()
        // Roundaround Maven hosts published Allay artifacts.
        maven {
            name = "RoundaroundMaven"
            url = uri("https://maven.rnda.dev/releases/")
        }
        gradlePluginPortal()
    }
    plugins {
        // Pin the Allay plugin version. Bump in lockstep with releases.
        id("me.roundaround.allay") version "0.1.0-SNAPSHOT"
    }
}

// Note: NOT setting RepositoriesMode.PREFER_SETTINGS — Allay registers
// project-level repositories (Roundaround Maven, the active loader's
// official Maven, optionally Maven Local) per SPEC §5.2, and PREFER_SETTINGS
// would emit warnings about each. Allay owns the repo set; settings just
// hosts plugin resolution.

rootProject.name = "samplelib"
