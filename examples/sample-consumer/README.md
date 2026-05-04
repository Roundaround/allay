# sample-consumer

A demo mod that exercises Allay's broad DSL surface. Read [`build.gradle.kts`](build.gradle.kts) for the annotated walkthrough; the source files under [`src/main/java/com/example/sampleconsumer/`](src/main/java/com/example/sampleconsumer/) demonstrate the annotation system (`@Entrypoint`, `@Mixin` + `implements InjectedInterface`, `@MixinEnv` override).

## Running it

This is a standalone Gradle build. From the repo root:

```sh
# 1. Publish the in-development Allay plugin to your Maven Local.
./gradlew :plugin:publishToMavenLocal

# 2. Invoke the sample build. With Gradle on your PATH:
cd examples/sample-consumer
gradle help --configuration-cache --warning-mode=fail
```

Or — without leaving the repo root — point Gradle at the project dir:

```sh
gradle -p examples/sample-consumer help --configuration-cache --warning-mode=fail
```

`gradle help` is enough to verify the plugin applies cleanly. `gradle build` would also work but pulls down the full Mojang game-artifact set on first invocation, which can take a few minutes; rerun `gradle build` to confirm the `--configuration-cache` is reused.

## What it demonstrates

- Required gradle.properties surface (SPEC §3.1).
- The `allay { … }` DSL: `constants { put(…) }`, `variants { create(…) }`, `annotations { … }`, `modrinth { … }`, `curseforge { … }`, `release { … }`.
- `@Entrypoint`-annotated classes for both `MAIN` and `CLIENT`.
- A `@Mixin` + `implements Mountable` pair that drives `updateInterfaceInjections`.
- A `@MixinEnv(CLIENT)` override.
- A library-bundling block (commented out — uncomment after you've published [`sample-library`](../sample-library/) to Maven Local).

The placeholder game classes under `placeholder/` exist so the sample compiles without pulling in the real Minecraft JAR. Replace them with the real game class FQNs (e.g. `net.minecraft.entity.Entity`) when you're targeting actual surfaces.
