# compat-canary

The smallest consumer that still exercises Allay's version-derived pipeline, built once per **(Minecraft version × loader)** cell so `allayVerifyDerivedVersions` has something real to check.

Unlike [`sample-consumer`](../sample-consumer/), this project pins **nothing** about the Minecraft version it targets. `minecraft_version`, `loader` and `loader_version` all arrive on the command line:

```sh
# 1. Publish the plugin under test.
./gradlew :plugin:publishToMavenLocal

# 2. Build one cell and verify what came out.
gradle -p testProjects/compat-canary build allayVerifyDerivedVersions \
  -Pminecraft_version=26.2 -Ploader=fabric -Ploader_version=0.19.3 \
  --configuration-cache --warning-mode=fail
```

That omission is the design. Allay serves every supported Minecraft version from one plugin build, so a value that quietly stopped varying with `minecraft_version` doesn't fail at a fork point — it stays wrong until someone builds an older branch. A canary that hardcoded a version couldn't tell you that.

## What it contains, and why that's all

| File | Why it's here |
|---|---|
| `src/main/…/mixin/CanaryMixin.java` | Makes the mixin pipeline run: annotation scan → generated `compatcanary.mixins.json` → manifest entry. |
| `src/main/…/placeholder/CanaryTarget.java` | The mixin's target. Deliberately **not** a Minecraft class — the canary compiles against every supported version, and a rename in any one of them would fail the matrix for a reason that has nothing to do with Allay. |
| `src/main/resources/assets/compatcanary/lang/en_us.json` | Gives the lang merge something to merge. |
| `src/{loader}/java/…` | The mod-entry class. The only loader-specific code, because each loader spells it with its own annotation — `@Mod` on NeoForge and Forge (the TOML patcher requires exactly one), `@Entrypoint` on Fabric. `build.gradle.kts` adds the matching `srcDir` from `-Ploader`. |

There is **no** `fabric.mod.json`, no `mods.toml`, and no `pack.mcmeta`. Allay synthesizes all three from scratch, and a hand-authored one would shadow the derivation the verify task is trying to check — `PackMetadataWriter` skips itself when the consumer authored a `pack.mcmeta`, and the manifest patchers leave an already-declared `minecraft` dependency alone.

## What gets checked

`allayVerifyDerivedVersions` compares Allay's output under `build/allay/resources/` against the targeted version's own metadata, and writes `build/allay/verify/derived-versions.txt`:

- **pack format** — emitted `pack_format` against `resource_major` from the client jar's `version.json`.
- **pack compat range** — `min_format` / `max_format` against the same `[major, minor]` pair.
- **Minecraft dependency** — the emitted range must admit the version it was built against and must *not* admit the next Minecraft line. Stated as two membership questions rather than an expected literal, so the check stays independent of the code that emitted it.
- **loader chain** — that Allay configured one at all. With `loader_version=latest` and an empty version cache, Allay degrades to java-library-only rather than throwing; without this assertion a matrix cell can report success having built nothing loader-shaped.
