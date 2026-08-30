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

rootProject.name = "compatcanary"
