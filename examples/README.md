# Allay Examples

Hand-runnable example projects demonstrating Allay's contract end-to-end. Each is a standalone Gradle build that pulls the Allay plugin from your local Maven Local — bring your own `gradle` binary on `PATH`, or drive them with the repo's own wrapper via `./gradlew -p examples/<name> …`.

| Project | What it shows |
|---|---|
| [`sample-library/`](sample-library/) | Library mode (`libraryMode()`). Disables every Allay-generated artifact step except the standard `jar`. Use this as the bundling target for `sample-consumer`. |
| [`sample-consumer/`](sample-consumer/) | The broad DSL surface — `constants`, `annotations`, `modrinth`, `curseforge`, `release`. Demonstrates the annotation system (`@Entrypoint`, `@Mixin` + `@InjectedInterface`, `@MixinEnv` override). |
| [`compat-canary/`](compat-canary/) | The opposite of the samples: the *smallest* consumer that still runs the version-derived pipeline, with `minecraft_version` / `loader` / `loader_version` supplied entirely by `-P`. Built once per supported (MC × loader) cell and checked with `allayVerifyDerivedVersions`. |

## Quick start

```sh
# From the repo root: publish the in-development Allay plugin to your Maven Local.
./gradlew :plugin:publishToMavenLocal

# Then drive any of them. Substitute the project name as needed.
./gradlew -p examples/sample-consumer help --configuration-cache --warning-mode=fail

# The canary needs its version axis supplied; see its README for the matrix.
./gradlew -p examples/compat-canary build allayVerifyDerivedVersions \
  -Pminecraft_version=26.2 -Ploader=fabric -Ploader_version=latest \
  --configuration-cache --warning-mode=fail
```

## Notes on what these samples do NOT cover

- **`runClient` / `runServer`**: the canonical `JavaExec` form is registered by Allay, but actually launching Minecraft requires a successful Mojang artifact fetch (`fetchVersionMetadata` + `fetchGameJars` + `fetchAssets`) plus a working OpenGL setup on the host. Run from your IDE or via the loader's own dev tooling for now.
- **Real publish to Modrinth / CurseForge**: requires real `modrinth_token` / `curseforge_token`. The samples set placeholder `projectId` values that won't resolve. Replace with a real project to test workflow 1 + 3.
- **Real library bundling**: the `dependencies { "libBundle"(…) }` block in `sample-consumer/build.gradle.kts` is commented out by default. Publish `sample-library` to Maven Local first, then uncomment to drive the bundling pipeline end-to-end.
