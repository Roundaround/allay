# Test projects

Small, hand-runnable Gradle builds that exercise Allay's contract end-to-end. These are **fixtures, not templates** — they pin an older Minecraft version on purpose and exist to be driven by CI and by the maintainer smoke runbook. If you want a project to copy, start from [`examplemod`](https://src.rnda.dev/Roundaround/mc-examplemod).

Each is a standalone Gradle build that pulls the Allay plugin from your local Maven Local — bring your own `gradle` binary on `PATH`, or drive them with the repo's own wrapper via `./gradlew -p testProjects/<name> …`.

| Project | What it covers | Driven by |
|---|---|---|
| [`compat-canary/`](compat-canary/) | The *smallest* consumer that still runs the version-derived pipeline, with `minecraft_version` / `loader` / `loader_version` supplied entirely by `-P`. Built once per supported (MC × loader) cell and checked with `allayVerifyDerivedVersions`. | `ci.yml` compat-matrix job |
| [`sample-library/`](sample-library/) | Library mode (`libraryMode()`). Disables every Allay-generated artifact step except the standard `jar`. The bundling target for `sample-consumer`. | `ci.yml` fixtures job |
| [`sample-consumer/`](sample-consumer/) | The broad DSL surface — `constants`, `annotations`, `modrinth`, `curseforge`, `release` — plus the annotation system (`@Entrypoint`, `@Mixin` + `@InjectedInterface`, `@MixinEnv` override). | `ci.yml` fixtures job + [`scripts/maintainer-smoke.md`](../scripts/maintainer-smoke.md) |

## Quick start

```sh
# From the repo root: publish the in-development Allay plugin to your Maven Local.
./gradlew :plugin:publishToMavenLocal

# Then drive any of them. Substitute the project name as needed.
./gradlew -p testProjects/sample-consumer help --configuration-cache --warning-mode=fail

# The canary needs its version axis supplied; see its README for the matrix.
./gradlew -p testProjects/compat-canary build allayVerifyDerivedVersions \
  -Pminecraft_version=26.2 -Ploader=fabric -Ploader_version=latest \
  --configuration-cache --warning-mode=fail
```

## Notes on what these samples do NOT cover

- **`runClient` / `runServer`**: the canonical `JavaExec` form is registered by Allay, but actually launching Minecraft requires a successful Mojang artifact fetch (`fetchVersionMetadata` + `fetchGameJars` + `fetchAssets`) plus a working OpenGL setup on the host. Run from your IDE or via the loader's own dev tooling for now.
- **Real publish to Modrinth / CurseForge**: requires real `modrinth_token` / `curseforge_token`. The samples set placeholder `projectId` values that won't resolve. Replace with a real project to test workflow 1 + 3.
- **Real library bundling**: the `dependencies { "libBundle"(…) }` block in `sample-consumer/build.gradle.kts` is commented out by default. Publish `sample-library` to Maven Local first, then uncomment to drive the bundling pipeline end-to-end.
