# Allay Examples

Hand-runnable example projects demonstrating Allay's contract end-to-end. Both are standalone Gradle builds that pull the Allay plugin from your local Maven Local — bring your own `gradle` binary on `PATH` (or use a wrapper).

| Project | What it shows |
|---|---|
| [`sample-library/`](sample-library/) | Library mode (`configureForLibrary()`). Disables every Allay-generated artifact step except the standard `jar`. Use this as the bundling target for `sample-consumer`. |
| [`sample-consumer/`](sample-consumer/) | The broad DSL surface — `constants`, `annotations`, `modrinth`, `curseforge`, `release`. Demonstrates the annotation system (`@Entrypoint`, `@Mixin` + `@InjectedInterface`, `@MixinEnv` override). |

## Quick start

```sh
# From the repo root: publish the in-development Allay plugin to your Maven Local.
./gradlew :plugin:publishToMavenLocal

# Then drive either sample. Substitute the project name as needed.
gradle -p examples/sample-consumer help --configuration-cache --warning-mode=fail
```

## Notes on what these samples do NOT cover

- **`runClient` / `runServer`**: the canonical `JavaExec` form is registered by Allay, but actually launching Minecraft requires a successful Mojang artifact fetch (`fetchVersionMetadata` + `fetchGameJars` + `fetchAssets`) plus a working OpenGL setup on the host. Run from your IDE or via the loader's own dev tooling for now.
- **Real publish to Modrinth / CurseForge**: requires real `modrinth_token` / `curseforge_token`. The samples set placeholder `projectId` values that won't resolve. Replace with a real project to test workflow 1 + 3.
- **Real library bundling**: the `library_id` / `library_version` properties in `sample-consumer/gradle.properties` (AL-002 — was the `library { … }` DSL block) are commented out by default. Publish `sample-library` to Maven Local first, then uncomment to drive the bundling pipeline (Phase 11) end-to-end.
