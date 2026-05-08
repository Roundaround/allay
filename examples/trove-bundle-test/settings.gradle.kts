// Trove bundling validation consumer (Trove TASKS.md Phase 4 / B7).
// Pulls Trove from Maven Local; run from the repo root first:
//   cd ../../allay && ./gradlew :plugin:publishToMavenLocal
//   cd ../trove   && ./gradlew publishToMavenLocal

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

rootProject.name = "trovetest"
