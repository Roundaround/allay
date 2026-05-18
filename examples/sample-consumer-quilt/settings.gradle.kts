// Standalone Gradle build — pulls the Allay plugin from Maven Local. Run
// `./gradlew :plugin:publishToMavenLocal` from the repo root before invoking
// this build.

pluginManagement {
    repositories {
        mavenLocal()
        maven {
            name = "RoundaroundMaven"
            url = uri("https://maven.rnda.dev/releases/")
        }
        gradlePluginPortal()
    }
    plugins {
        id("me.roundaround.allay") version "0.1.0-SNAPSHOT"
    }
}

// Note: NOT setting RepositoriesMode.PREFER_SETTINGS — Allay registers
// project-level repositories (Roundaround Maven, the active loader's
// official Maven, optionally Maven Local) per SPEC §5.2, and PREFER_SETTINGS
// would emit warnings about each. Allay owns the repo set; settings just
// hosts plugin resolution.

rootProject.name = "samplequiltconsumer"
