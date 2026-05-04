# Maintainer smoke-tests

End-to-end validation steps for SPEC items that aren't gated by CI because they require real Mojang downloads, real platform credentials, or per-user filesystem state. Run these by hand before cutting a release.

## Prerequisites

```sh
./gradlew :plugin:publishToMavenLocal
```

## 1. Real-Mojang `assemble` smoke

Phase 18 SPEC: "CI matrix runs `./gradlew build`, `./gradlew runClient` (smoke), `./gradlew publishToMavenLocal` against a sample consumer mod with `--configuration-cache --warning-mode=fail`." The CI workflow gates on `gradle help` rather than `gradle build` because `build` triggers Phase 5's `fetchVersionManifest` → `fetchVersionMetadata` → `fetchGameJars` → `fetchAssets` chain, which downloads ~100 MB from Mojang's CDN on a cold cache. Reliable in CI but slow + flaky.

Run manually:

```sh
gradle -p examples/sample-consumer build \
  --configuration-cache --warning-mode=fail

# Second run should be UP-TO-DATE:
gradle -p examples/sample-consumer build \
  --configuration-cache --warning-mode=fail
```

## 2. `runClient` smoke

```sh
gradle -p examples/sample-consumer runClient
```

Watch for the Minecraft window. Close it, confirm Gradle exits cleanly. Requires a working OpenGL setup on the host (won't work on a headless CI runner).

## 3. `publishToMavenLocal` against the sample

```sh
gradle -p examples/sample-consumer publishToMavenLocal --warning-mode=fail
ls ~/.m2/repository/com/example/sampleconsumer/0.1.0-beta+26.1/
```

Expect: the JAR + sources JAR + POM + module metadata file. With variants declared, also expect `sampleconsumer-0.1.0-beta+26.1-ALPHA.jar` and `sampleconsumer-0.1.0-beta+26.1-BETA.jar` (plus their `-sources.jar` siblings).

## 4. Hash-mismatch test

Phase 18 SPEC: "Corrupt a cached game JAR and confirm the build fails loudly."

```sh
# Pre-populate the cache.
gradle -p examples/sample-consumer fetchGameJars

# Corrupt one of the downloaded JARs.
truncate -s 100 ~/.gradle/caches/allay/game/versions/26.1/client.jar

# Re-run; expect a hash-mismatch failure with both expected + actual hashes.
gradle -p examples/sample-consumer build
```

Failure message should mention both the expected SHA-1 and the corrupted file's SHA-1.

## 5. Exclusive-content-filter enforcement

Phase 18 SPEC: "A sample consumer with `library.local = true` must not resolve any non-library group from Maven Local."

Add `library.local = true` to `examples/sample-consumer/build.gradle.kts`:

```kotlin
allay {
    library {
        coordinates.set("com.example:samplelib")
        version.set("0.1.0")
        local.set(true)
        modules.set(setOf("core"))
    }
}
```

Then publish a fake library to Maven Local with the right coordinate, and confirm Gradle resolves it from `~/.m2/repository/com/example/samplelib-core/...` while NOT pulling unrelated artifacts from Maven Local. Verify by also publishing a same-named-different-group artifact and confirming it's NOT picked up.

## 6. Real platform-publish dry run

Add real `modrinth_token` and a real Modrinth `projectId` for a staging project. Run:

```sh
gradle -p examples/sample-consumer publishToModrinth
```

Expect a successful upload. Check `examples/sample-consumer/.gradle/allay/release/published-versions.json` for the cached version ID.

Same shape for CurseForge with `curseforge_token` + a real numeric `projectId`.
