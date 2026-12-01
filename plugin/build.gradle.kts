plugins {
    `java-gradle-plugin`
    `maven-publish`
}

group = "me.roundaround"
version = providers.gradleProperty("allay_version").get()

base {
    archivesName.set("allay")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Xlint:deprecation")
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(libs.gson)
    implementation(libs.asm)
    implementation(libs.asm.tree)
    // Shadow plugin pulled in as a library dep (not via plugins{}) so Allay
    // can apply it via PluginManager only when a consumer opts into library
    // bundling — keeps it off the classpath of consumers that don't bundle.
    implementation(libs.shadow)
    // Gradle's embedded Kotlin (always on a consumer's build-script runtime)
    // so the release DSL can accept a `ClosedRange<String>` for the
    // `minecraftVersions("26.1".."26.1.2")` syntax. compileOnly — provided at
    // runtime by every Gradle build that evaluates a Kotlin DSL script.
    compileOnly(gradleKotlinDsl())

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

gradlePlugin {
    plugins.create("allay") {
        id = "me.roundaround.allay"
        displayName = "Allay"
        description = "Self-contained Gradle plugin for Minecraft 26.1+ mod development."
        implementationClass = "me.roundaround.allay.AllayPlugin"
    }
}

val apiSourceSet = sourceSets.create("api")

val apiJar by tasks.registering(Jar::class) {
    archiveClassifier.set("api")
    from(apiSourceSet.output)
}

val apiSourcesJar by tasks.registering(Jar::class) {
    archiveClassifier.set("api-sources")
    from(apiSourceSet.allJava)
}

tasks.named("assemble") {
    dependsOn(apiJar, apiSourcesJar)
}

dependencies {
    "compileOnly"(apiSourceSet.output)
    "testImplementation"(apiSourceSet.output)
}

val functionalTestSourceSet = sourceSets.create("functionalTest")

configurations["functionalTestImplementation"].extendsFrom(configurations["testImplementation"])
configurations["functionalTestRuntimeOnly"].extendsFrom(configurations["testRuntimeOnly"])

dependencies {
    // ASM available in functional tests for synthesizing real .class files in
    // fixture JARs (Shadow's relocation fails on fake CAFEBABE blobs).
    "functionalTestImplementation"(libs.asm)
    // Main plugin classes on the functional-test compile classpath so tests
    // can drive production helpers directly — e.g. seeding the version cache
    // via VersionDefaultsCache.write() instead of hand-rolling JSON.
    // (java-gradle-plugin's testSourceSets() only wires the plugin-under-test
    // metadata onto the runtime classpath, not main's output onto compile.)
    "functionalTestImplementation"(sourceSets["main"].output)
}

val javaToolchains = extensions.getByType<JavaToolchainService>()

val functionalTest by tasks.registering(Test::class) {
    testClassesDirs = functionalTestSourceSet.output.classesDirs
    classpath = functionalTestSourceSet.runtimeClasspath
    useJUnitPlatform()
    // withPluginClasspath() injects the plugin, but not the `me.roundaround:allay`
    // api artifact CompilationConfigurator puts on every consumer's compileOnly —
    // the inner builds resolve that from Maven Local like a real consumer does.
    dependsOn(tasks.named("publishToMavenLocal"))
    // Inner builds are Allay's own consumers, so they take it from Maven Local.
    environment("ORG_GRADLE_PROJECT_allay_plugin_maven_local", "true")
    // TestKit spawns its inner builds on the runner's JVM, and those builds
    // compile consumer sources at Allay's default java_version (25) through
    // `options.release` — which javac 17 cannot emit. The plugin itself must
    // stay on 17 for Gradle compatibility, so only the runner moves.
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(25))
    })
    // Gradle's native-platform loads a native lib into the TestKit client JVM.
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("allay.test.expectedVersion", project.version.toString())
}

gradlePlugin.testSourceSets.add(functionalTestSourceSet)

tasks.named<Task>("check") {
    dependsOn(functionalTest)
}

tasks.named<Test>("test") {
    useJUnitPlatform()
    systemProperty("allay.test.expectedVersion", project.version.toString())
}

tasks.named<ProcessResources>("processResources") {
    val versionString = project.version.toString()
    inputs.property("version", versionString)
    filesMatching("me/roundaround/allay/version.properties") {
        expand("version" to versionString)
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        if (name == "pluginMaven") {
            artifactId = "allay"
            artifact(apiJar)
            artifact(apiSourcesJar)
        }
        pom {
            name.set("Allay")
            description.set(gradlePlugin.plugins.getByName("allay").description)
            url.set("https://github.com/Roundaround/allay")
            licenses {
                license {
                    name.set("The Apache License, Version 2.0")
                    url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                }
            }
            developers {
                developer {
                    id.set("roundaround")
                    name.set("Roundaround")
                    url.set("https://github.com/Roundaround")
                }
            }
            scm {
                url.set("https://github.com/Roundaround/allay")
                connection.set("scm:git:https://github.com/Roundaround/allay.git")
                developerConnection.set("scm:git:ssh://git@github.com/Roundaround/allay.git")
            }
            issueManagement {
                system.set("GitHub")
                url.set("https://github.com/Roundaround/allay/issues")
            }
        }
    }

    // Mirrors the consumer-side gating Allay itself applies (PublishingConfigurator):
    // the remote only registers when both credentials are present, so a
    // credentials-free `publishToMavenLocal` still works for development.
    // Both publications must reach the remote — `pluginMaven` carries the
    // artifact, `allayPluginMarkerMaven` is what `plugins { id(...) version ... }`
    // resolves against.
    val mavenUser = providers.gradleProperty("releaseMavenUser").orNull
    val mavenPass = providers.gradleProperty("releaseMavenPass").orNull
    if (mavenUser != null && mavenPass != null) {
        repositories {
            maven {
                name = "RoundaroundMaven"
                url = uri("https://maven.rnda.dev/releases/")
                credentials {
                    username = mavenUser
                    password = mavenPass
                }
            }
        }
    }
}
