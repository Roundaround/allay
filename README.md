# Allay

A self-contained Gradle plugin for Minecraft mod development on **Minecraft 26.1+**. Allay owns the whole pipeline itself — game-artifact resolution from Mojang, asset and native-library provisioning, loader patching, run configs, annotation-driven mod metadata, build-time constants, library bundling, game tests, data generation, and Maven, Modrinth and CurseForge publishing — without applying any upstream mod-toolchain plugin.

> **Status:** pre-1.0 (see the [changelog](CHANGELOG.md)). Feature-complete; some end-to-end smoke paths live in [`scripts/maintainer-smoke.md`](scripts/maintainer-smoke.md) rather than CI because they depend on real Mojang downloads or per-user filesystem state.

## Contents

**Start here** — [Why Allay](#why-allay) · [Features](#features) · [Getting started](#getting-started) · [Day-to-day](#day-to-day)

**Doing the work** — [Multi-loader projects](#multi-loader-projects) · [Data generation](#data-generation) · [Class tweakers](#class-tweakers) · [Bumping Minecraft](#bumping-minecraft) · [Cutting a release](#cutting-a-release) · [Mod-page descriptions](#mod-page-descriptions) · [Game tests](#game-tests)

**Reference** — [DSL](#dsl-reference) · [Annotations](#plugin-defined-annotations) · [Per-loader notes](#per-loader-notes) · [Tasks](#public-task-surface) · [Properties](#property-surface) · [Troubleshooting](#troubleshooting)

**Working on Allay** — [Test projects](#test-projects) · [Building from source](#building-from-source) · [Documentation](#documentation)

## Why Allay

Modern Minecraft (26.1+) ships official mappings, so the obfuscation gap that historically forced mod toolchains to depend on Loom, ForgeGradle, or NeoGradle is gone. Allay leans into that:

- **No upstream mod-toolchain plugin.** Just stock Gradle (`java-library`, `maven-publish`) plus the shading plugin. Allay does its own Mojang-manifest fetching, native-library extraction, loader patching, and run-config generation.
- **Configuration-cache compatible by construction.** Every operation that produces files or reads inputs is a Gradle task with explicit `@Input` / `@OutputDirectory` declarations. Configuration time only registers tasks and wires lazy `Provider`s — it never opens JARs, substitutes templates, or downloads.
- **Fabric, NeoForge and Forge as equals.** Each loader is one entry in a single `LoaderProfile` catalog, and a multi-loader mod is one subproject per loader.

## Features

A 5-line `gradle.properties` and a 3-line `build.gradle.kts` produce a working dev environment. From there:

- **Annotation-driven metadata** — `@Entrypoint`, `@Mixin`, `@MixinEnv`, `@InjectedInterface`, ASM-scanned (not APT) and folded into the active loader's manifest at build time.
- **Build-time `Constants` class** — group ID, mod ID, version, and user-defined values exposed as Java compile-time literals in the consumer source set.
- **Library bundling** — binary-JAR-only consumption with lang merge, mixin-config merge, and per-consumer package relocation at shading time. Library source is never extracted into the consumer source set.
- **Library mode** — `libraryMode()` flips a project into "this project IS the library", disabling bundling-related steps so it publishes a normal JAR.
- **Maven publishing** — a `maven` publication at `{group_id}:{mod_id}:{mod_version}+{minecraft_version}`, its POM's name, license, authors, SCM and issue tracker taken from the same `allay { }` fields that fill the loader manifest. `publishLocal` needs no credentials.
- **Modrinth + CurseForge** — upload a version, retro-fit its Minecraft and loader compatibility later, and refresh the project page, as three independent workflows. One build can span several Minecraft versions, and every publish task takes `--preview` for a credential-free dry run. See [Cutting a release](#cutting-a-release).
- **Dev launches against a real Microsoft account** — `allayLogin` once, `runClientAuthenticated` from then on. Same task surface across Fabric, NeoForge, Forge; no runtime mod required.
- **Game tests** — `@ServerGameTest` / `@ClientGameTest` classes, discovered at build time and run against a real dedicated server or client on every loader. See [Game tests](#game-tests).
- **IDE run configs** — `generateRunConfigs` emits IntelliJ XML, Eclipse `.launch`, and VS Code `launch.json` entries via marker-based merge so user-edited files stay untouched on re-runs.
- **Source-tree interface-injection updater** — `updateInterfaceInjections` scans source files (no compilation needed) for `@InjectedInterface` + `@Mixin` and writes resolved entries directly into the source mod manifest, breaking the manifest-needs-compile / compile-needs-manifest cycle.
- **Data generation (loader-neutral)** — mark a provider with `@DataGen` and run `./gradlew runData`; one run produces the assets every loader ships. See [Data generation](#data-generation).
- **Class tweakers (access wideners, interface injection, enum extension)** — one `{modId}.classtweaker` file, routed verbatim to Fabric and translated to an access transformer for NeoForge / Forge. See [Class tweakers](#class-tweakers).

Rounding out the developer-convenience surface: `prepareDevWorld`, `cleanGameArtifacts`, `cleanAllayCache`, `deleteCachedPlugin`, `openMavenLocalRepo`. Full task table in [§ Public task surface](#public-task-surface) below.

## Getting started

The fastest path is to copy [`examplemod`](https://github.com/Roundaround/mc-examplemod) — a real multi-loader mod that exercises the whole feature surface — and edit the property values. Below is the manual recipe.

### `settings.gradle.kts`

```kotlin
pluginManagement {
    repositories {
        maven {
            name = "RoundaroundMaven"
            url = uri("https://maven.rnda.dev/releases/")
        }
        gradlePluginPortal()
    }
    plugins {
        id("me.roundaround.allay") version "0.1.8"
    }
}

// Note: do NOT set RepositoriesMode.PREFER_SETTINGS — Allay registers
// project-level repositories itself, and PREFER_SETTINGS would emit
// warnings about each.

rootProject.name = "yourmod"
```

### `gradle.properties`

```properties
# Required.
group_id=com.example
mod_id=yourmod
mod_version=0.1.0
minecraft_version=26.1
loader_version=latest

# Optional. Uncomment as needed.
# loader=fabric            # fabric (default) | neoforge | forge
# fabric_version=latest
# mod_menu_version=latest

org.gradle.parallel=true
org.gradle.caching=true
org.gradle.configuration-cache=true
```

`loader_version`, `fabric_version` and `mod_menu_version` all accept the literal `latest`, which resolves from the committed `gradle/allay-versions.json` lockfile first and then a per-user cache of curated version pairings keyed by `minecraft_version`. Prefer it over a pinned literal: the pin is what rots when you bump Minecraft. Both are written by [`allayResolveVersions`](#public-task-surface), which is also the fix for a build that fails with *"`loader_version=latest` requested for `minecraft_version=X` but the version cache has no value for this field"* — run it after every `minecraft_version` change and commit the lockfile, so a clean checkout (or CI) builds with the versions that were current when the branch was cut instead of whatever is current when it happens to build.

### `build.gradle.kts`

```kotlin
plugins {
    id("me.roundaround.allay")
}

allay {
    constants {
        put("MAX_ENTITIES", 256)
        put("DEBUG", true)
    }

    // annotations { … } is omitted: all three sub-features are on by
    // default. Toggle them with `annotations { entrypoints { enabled =
    // false } }` etc. when a project doesn't use one.
}
```

That's the minimum. Now bootstrap the dev environment:

```sh
./gradlew allaySetup
```

`allaySetup` resolves the `latest` sentinels, downloads and patches the game JARs, generates the patched sources the IDE attaches, and prepares the dev working directory. **Run it after cloning and after every `minecraft_version` change** — everything else assumes it has run.

Allay's tasks are spread across seven groups so they cluster in IntelliJ's Gradle tool window: `allay setup`, `allay run`, `allay test`, `allay publishing`, `allay auth`, `allay cleanup` and `allay datagen`. List one with `./gradlew tasks --group "allay setup"`, or see [§ Public task surface](#public-task-surface) for the full table.

## Day-to-day

Once `allaySetup` has run, the loop is short:

```sh
./gradlew runClient                 # launch the dev client
./gradlew runServer                 # launch a real dedicated server
./gradlew build                     # compile, process, shade, jar
./gradlew runData                   # regenerate data-gen output
```

A few things worth knowing about that loop:

- **`runServer` is a real dedicated server**, not a client with `--nogui`. It boots off a client-stripped JAR, so it reproduces server-only crashes — a client class touched on a both-sided path fails here and passes under `runClient`. Check it before every release.
- **`runClientNoMod` / `runServerNoMod`** launch the same thing without your mod, pruning any jar a previous run staged into `run/mods/`. This is the A/B for "is this bug mine or vanilla's?".
- **Log in once per machine** with `./gradlew allayLogin` (a device-code flow — it prints a URL and a code), then use `runClientAuthenticated` whenever you need a real account: multiplayer, skins, realms. `allayWhoami` prints the cached identity and token expiry; `allayLogout` clears it. The credentials live in `{gradleUserHome}/caches/allay/auth/`, so one login serves every Allay project.
- **`prepareDevWorld` owns `run/`** — `options.txt` and `eula.txt`. Every run and game-test task depends on it, so you rarely invoke it directly. Override its inputs without a DSL block:

  ```kotlin
  import me.roundaround.allay.devworld.PrepareDevWorldTask

  tasks.named<PrepareDevWorldTask>("prepareDevWorld") {
      optionsTxtSoundMusic.set(0.25)
  }
  ```

### Regenerating things

| When | Run |
|---|---|
| After cloning, or after changing `minecraft_version` | `allaySetup` |
| After a `latest` sentinel fails to resolve | `allayResolveVersions` |
| After adding or moving an `@InjectedInterface` | `updateInterfaceInjections` |
| After changing a `@DataGen` provider | `runData` |
| To refresh IDE run configs | `generateRunConfigs` |

`generateRunConfigs` writes IntelliJ, Eclipse and VS Code entries, and merges rather than overwrites: files it owns carry an `allay:managed` marker. Delete the marker to take ownership of a file and Allay will leave it alone from then on.

## Multi-loader projects

A multi-loader mod is one Gradle subproject per loader plus a non-project `common/` directory for shared source. Scaffold it with:

```sh
./gradlew bootstrapLoaderSubprojects     # root project only
```

Each loader subproject applies Allay and carries only what genuinely differs — `loader`, `loader_version`, and loader-specific pins like `fabric_version`. Everything shared (`group_id`, `mod_id`, `mod_version`, `minecraft_version`) lives in the root `gradle.properties`; Allay checks the subproject's file first and falls back to the root. (A multi-subproject *library* that publishes one artifact per module and loader is the exception: each subproject's own file carries its own `mod_id`. [Trove](https://github.com/Roundaround/trove) is laid out that way.)

For runtime dispatch — "which loader am I on right now?" — use stock `ServiceLoader`: declare the interface in `common/`, ship a `META-INF/services/<fqn>` entry from each loader subproject. No Allay API is involved.

### One `allay { }` block for every loader

Apply Allay in the root `build.gradle.kts` too and the root becomes an *umbrella*. Allay recognizes one by its subprojects and missing `loader_version`, registers only the `allay { }` extension and `bootstrapLoaderSubprojects` there, and skips compiling, running and publishing. Whatever the umbrella's `allay { }` block sets becomes the default for every loader subproject, so a subproject's own block carries only what differs:

- **Inherited:** the mod metadata (`displayName`, `description`, `license`, `authors`, `repository`, `homepage`, `issues`, `icon`, `logoFile`, `requiredSide`, `archivesSuffix`, `commonSourcesDir`) and the `annotations`, `datagen`, `gametest`, `modrinth`, `curseforge` and `release` blocks. A subproject's `modrinth` / `curseforge` dependencies add to the umbrella's rather than replacing them.
- **Shared output:** the umbrella's `constants { }` generates one `Constants.java` that every loader subproject compiles, beside its own `{Loader}Constants.java`.
- **Umbrella only:** `publishLoaderOrder` — see [Publishing every loader at once](#publishing-every-loader-at-once).
- **Per subproject only:** library bundling. Each loader declares its own `libBundle` dependencies.

Under an umbrella, `common/src/main/java` and `common/src/main/resources` are also attached to every loader subproject's main source set automatically. Set `commonSourcesDir` on the umbrella to use a different directory, or to `""` to turn it off. Without an umbrella, each loader subproject attaches `common/` itself:

```kotlin
sourceSets.main {
    java.srcDir("../common/src/main/java")
    resources.srcDir("../common/src/main/resources")
}
```

### Enabling and disabling a loader

Loader support is rarely uniform: a new Minecraft release lands on Fabric first and the others follow over weeks. Allay supports that directly, and there are two mechanisms with different meanings.

**Leave it out of `settings.gradle.kts`** — the subproject stops being part of the build entirely. Nothing configures it, nothing resolves its dependencies, and the IDE won't show it. This is what you want when a loader has *no build at all* for your Minecraft version:

```kotlin
// forge deferred: no upstream 26.3 build yet (its subproject stays in-tree).
listOf("fabric", "neoforge").forEach { loader ->
    val path = ":$loader"
    include(path)
    project(path).projectDir = file(loader)
}
```

Note what does *not* happen: the `forge/` directory stays on disk with its sources intact. Re-enabling is a one-line edit to that list once upstream ships.

**Set `allay_disabled=true`** in the subproject's `gradle.properties` — it stays in the build and the IDE still treats it as a Java project, but Allay applies only `java-library` and runs no further configurators. Use this when you want the subproject visible and navigable while its loader is broken or mid-migration.

The first is cheaper and is the usual answer. Reach for the second when losing IDE visibility would cost you more than the configuration time.

### When a loader catches up

Re-enabling is deliberately small. Add the loader back to the `settings.gradle.kts` list, refresh the version cache, and verify:

```sh
./gradlew allayResolveVersions
./gradlew :neoforge:build
./gradlew :neoforge:runServerGameTests
```

`runServerGameTests` is the gate that matters. Compiling proves your source matches the new API; only a real server boot proves your **mixins still apply** — injection points drift between loaders far more often than method signatures do.

If your project consumes a bundled library, check that the library's own build offers the loader at the same version before you start; a library that publishes per-loader artifacts has to add the loader on its side first.

## Data generation

Data generation runs vanilla `net.minecraft.data` against the raw client JAR, with no loader and no launch profile. Mark a provider with `@DataGen`, implement `AllayDataGenerator` (a Fabric-style helper surface from the `trove-datagen` library), bundle that library via `libBundle`, and run `./gradlew runData`:

```java
import me.roundaround.allay.api.DataGen;
import me.roundaround.trove.datagen.AllayDataGenerator;
import me.roundaround.trove.datagen.Pack;

@DataGen
public class MyData implements AllayDataGenerator {
    @Override public void onInitializeDataGenerator(Pack pack) { /* register recipe/tag/model/… providers */ }
}
```

```kotlin
// build.gradle.kts
dependencies {
    "libBundle"("me.roundaround:trove-datagen")
}
```

```sh
./gradlew runData   # writes into src/main/generated (committed; folded into resources)
```

Because no loader is on the classpath, one `runData` produces identical assets for Fabric, NeoForge, and Forge. `@DataGen` is found by the build-time ASM scan and never written into a loader manifest.

`trove-datagen` provides the Fabric-style provider base classes you register on the `Pack` — models, tags, recipes, language, and block loot. See [Trove's README — Data generation](https://github.com/Roundaround/trove#data-generation) for the provider API and per-type examples, and [`examplemod`](https://github.com/Roundaround/mc-examplemod) for a worked multi-loader usage. The output directory and an on/off toggle live in the `datagen { }` block — see the [DSL reference](#dsl-reference).

## Class tweakers

Author one `{modId}.classtweaker` in Fabric's [Class Tweaker format](https://docs.fabricmc.net/develop/class-tweakers/). Fabric builds get it verbatim; NeoForge / Forge builds get it translated to `META-INF/accesstransformer.cfg`. Allay patches the hook into `fabric.mod.json` or the TOML manifest on its own.

### Fabric-only directives

Class Tweakers ship five directives; the visibility-modification trio (`accessible`, `extendable`, `mutable`) translates cleanly to Forge / NeoForge access transformers, but two structural directives plus the `transitive-` prefix have no AT analog and are dropped from the AT-side output:

| Directive | Fabric | NeoForge / Forge AT | Notes |
|---|---|---|---|
| `accessible class X` | ✅ as authored | ✅ → `public X` | Visibility widening; the load-bearing common case. |
| `accessible field X y D` | ✅ as authored | ✅ → `public X y` (descriptor dropped — AT identifies fields by name alone) | |
| `accessible method X y D` | ✅ as authored | ✅ → `public X y(D)` (descriptor concatenated onto name) | |
| `extendable class X` | ✅ as authored | ✅ → `public-f X` | Strips final. AT forces `public-f` because it cannot strip-final without also setting visibility. |
| `extendable method X y D` | ✅ as authored | ✅ → `public-f X y(D)` | Same asymmetry as `extendable class`. |
| `mutable field X y D` | ✅ as authored | ✅ → `public-f X y` | |
| `inject-interface X I[<sig>]` | ✅ as authored | ❌ **skipped** | No AT analog. For cross-loader interface injection, use Allay's `@InjectedInterface` source-code annotation instead — it produces the right output for all three loaders via the existing `processAnnotations` → manifest pipeline. |
| `extend-enum X NAME` | ✅ as authored | ❌ **skipped** | No AT analog. There's no cross-loader Allay surface for enum extension today; either constrain the feature to Fabric builds, or implement a per-loader registration path in your own code for the values you care about. |
| `transitive-` prefix on any of the above | ✅ as authored | ⚠️ prefix dropped; underlying directive still emits if AT-supports it | AT has no transitivity. The targeted modification still emits on AT without propagating to downstream mods. |

When you author an `inject-interface` or `extend-enum` directive in a class tweaker file, the Fabric builds receive it untouched; the NeoForge / Forge builds simply omit those lines from the generated AT. There's no build error — the directive is parsed and preserved on the Allay-internal model so library merging still understands it; only the AT-side writer drops it.

## Bumping Minecraft

One Allay builds every supported Minecraft version, so a retarget is a property change plus whatever the game's API actually broke:

```sh
# 1. Edit minecraft_version in gradle.properties, then:
./gradlew allayResolveVersions     # refresh the cache + lockfile for the new version (commit the lockfile)
./gradlew allaySetup               # re-provision jars, sources, dev world
./gradlew build                    # find what the API broke
```

This is where keeping the version properties on `latest` pays off (see [`gradle.properties`](#gradleproperties)): nothing pinned needs hunting down.

Two things that bite:

- **Loaders arrive at different times.** Drop the ones with no build yet out of `settings.gradle.kts` and ship the rest — see [Enabling and disabling a loader](#enabling-and-disabling-a-loader). Holding the whole mod for the slowest loader helps nobody.
- **`build` is not the gate.** A migration that compiles can still fail at runtime when a mixin's injection point moved. Run `runServerGameTests` on every loader, and `runClientGameTests` for anything client-facing.

Finish with `allayVerifyDerivedVersions`, which checks the values Allay *derived* from the new version — pack format, manifest version range — against that version's own metadata, so a value that quietly stopped varying with `minecraft_version` fails loudly instead of shipping.

## Cutting a release

Three independent workflows, each runnable on its own:

1. **Upload a new version** — `publishToModrinth`, `publishToCurseForge`
2. **Retro-fit compatibility onto a published version** — `updateModrinthCompatibility`, `updateCurseForgeCompatibility`, `updateCompatibility`
3. **Refresh the project page** — `updateModrinthDescription`, `updateCurseForgeDescription`, `updateDescription`, `renderDescriptions`

`publishMod` chains 1 + 3 for every configured platform.

### Before you push the button

```sh
./gradlew build                          # green on every loader
./gradlew runServerGameTests             # per loader — the release gate
./gradlew publishToModrinth --preview    # resolve everything, upload nothing
```

`--preview` prints the fully resolved metadata — title, version string, game versions, loaders, environments, dependencies, files, changelog — in a boxed layout, and needs no token and no network. It is the cheapest way to catch a wrong changelog or an unexpected game-version span, so make it the habit.

It is available on each publish and update task individually, **not** on the `publishMod` aggregator — preview one platform before chaining the real thing.

### The release DSL

```kotlin
allay {
    release {
        versionType.set("beta")                 // inferred from -alpha/-beta when unset
        minecraftVersions("26.1".."26.1.2")     // expands against the Mojang manifest
        changelogDir.set(file("changelogs"))    // picks changelogs/{mod_version}.md
        descriptionFile.set(file("DESCRIPTION.md"))
        sourcesJar.set(false)                   // Maven always ships sources regardless
        environments("client")                  // CF Environment tag; default client + server
    }
}
```

Changelog precedence is inline `changelog(...)` → `changelogFile` → `changelogDir`. A `changelogDir` scales best: one file per version, named after `mod_version`, picked up automatically and immutable once released.

Version naming is derived, not configured. The version title reads `"{mod_version} for {mcRange} {Loader}"`; the Modrinth slug is `"{mod_version}+{minecraft_version}-{loader}"`, loader-distinct so all loaders coexist in one project.

### Publishing every loader at once

From a multi-loader root, `./gradlew publishMod` runs in every loader subproject. The uploads are sequenced by `allay.publishLoaderOrder` (default `[forge, neoforge, fabric]`) so the loader you list last lands as the newest version on the mod page — usually Fabric, since that is what most visitors want.

### Maven

`publishLocal` publishes to your Maven Local and needs no credentials. `publishRelease` publishes to the repository at `releaseMavenUrl` and is only registered when that and both `releaseMavenUser` / `releaseMavenPass` are set. The publication always includes a sources JAR; `release.sourcesJar` only controls the Modrinth / CurseForge upload.

The POM is filled from the mod metadata in `allay { }`: `name` from `displayName`, `description`, `url` from `homepage` (else `repository`), the license from `license`, one developer per entry in `authors`, SCM from `repository`, and the issue tracker from `issues`. Anything unset is left out of the POM.

### Credentials

`modrinth_token` and `curseforge_token` belong in `~/.gradle/gradle.properties`, never in the repo. A platform with no `projectId` is skipped silently; a platform with a `projectId` but no token fails loudly rather than half-publishing.

CurseForge has no project-body API, so `updateCurseForgeDescription` renders to `build/release/curseforge-description.md` for you to paste. `updateCurseForgeCompatibility` is best-effort for the same reason: with no read endpoint it can only *set* the full Minecraft list, so `--remove-version` is unsupported and an empty result is refused rather than silently clearing your compatibility.

### Retro-fitting a published version

Two things drift on a mod page after upload: a point release lands (`26.1.2`) after the version was tagged `26.1`, or a Fabric build was uploaded before `release.loaders` listed `quilt`. Both are one command, run in the loader subproject that published the version:

```sh
./gradlew :fabric:updateCompatibility --add-version=26.1.1 --add-version=26.1.2   # widen the MC range
./gradlew :fabric:updateCompatibility --add-version=26.2 --add-loader=quilt          # add a loader
./gradlew :fabric:updateCompatibility --target-version=2.0.0+26.2-fabric --add-version=26.2 --add-loader=quilt --preview
```

`--target-version` targets a version other than the current build's (it can't be `--version` — Gradle owns that flag); `--preview` prints the resolved change without touching the network. Modrinth merges into what is already there, so `--add-version` is idempotent. CurseForge replaces the whole array, so always pass the *complete* MC list the file should carry — and the file must have been published from this machine (its id lives in `.gradle/allay/release/published-versions.json`), otherwise the task tells you to edit the page by hand.

## Mod-page descriptions

The mod pages and the README serve different readers, so Allay renders them from
a file of their own. Precedence: explicit `release.descriptionFile`, else
`DESCRIPTION.md`, else `README.md` — each tried in the current project then the
root project, so a multi-loader consumer keeps one shared source at the repo root.

Author `DESCRIPTION.md` once, in Modrinth-flavored markdown. Run
`./gradlew renderDescriptions` and Allay writes one clean file per platform to
`build/release/`. Paste from those, never from the source — the markers never
reach your clipboard.

Four marker kinds. The marker comments themselves never appear in the output:

| Marker | Effect |
|---|---|
| `<!-- modpage:hide -->` … `<!-- /modpage:hide -->` | Dropped from every mod page; kept on GitHub. |
| `<!-- modpage:keep -->` … `<!-- /modpage:keep -->` | Whole-file whitelist — when any appear, *only* their contents are published. |
| `<!-- modrinth:only -->` / `<!-- curseforge:only -->` | Per-block: published to that host only. |
| `<!-- modrinth:hide -->` / `<!-- curseforge:hide -->` | Per-block: published everywhere except that host. |

`modpage:*` is whole-file; the host scopes are per-block and never discard the
surrounding document.

Most differences between the two pages are structural rather than editorial, so
Allay handles them without a second copy to keep in sync. The CurseForge render
mechanically downgrades what its description editor cannot display:

- `<details>` / `<summary>` becomes an `###` heading plus the body. CurseForge
  strips `<details>` outright, which would silently flatten a collapsible into an
  unlabeled wall of text.
- In-page anchor links (`[Configuration](#configuration)`) become bold text.
  CurseForge has no heading anchors, so the link would be dead. External links
  are untouched.

Reach for a host marker only when the difference is genuinely editorial — a
"also available on …" cross-link, say.

## Game tests

Allay ships a build-time harness. Annotate a class and it is discovered by an ASM scan of the `gametest` source set — no registration, no manifest entry:

| Annotation | Runs under | Needs |
|---|---|---|
| `@ServerGameTest` | `runServerGameTests` | Headless. A local or release-cut gate, not a per-push CI step. |
| `@ClientGameTest` | `runClientGameTests` | A real window. Maintainer-local. |
| `@IntegrationGameTest` | `runIntegrationTests` | Both — experimental, see the task table. |

In a multi-loader project the three tasks take one build-wide lock, so `./gradlew runServerGameTests` at the root runs the loaders one after another.

The runtime side (assertions, world building, screenshots) comes from the `trove-{loader}-gametest` library on the `gametestImplementation` configuration. Allay shades it into a separate relocated test-only mod, staged into `run/mods/` for the run and pruned afterwards.

Both run tasks print a pass/fail overview and fail the build on any failure. `scanGameTests` reports what the scanner found — run it when a test you expect isn't executing.

Client test runs leave your mouse and keyboard alone. With `trove-gametest` 1.9.3+26.4 (1.8.6 on 26.1–26.3), the game ignores real input, never locks or moves the cursor, and opens its window without taking focus. On 26.1 and 26.2, NeoForge's and Forge's loading windows can still take focus once at launch. To watch a run and use it yourself, pass `-Pallay.gametest.handsOff=false`.

### Selecting what runs

| Want | Do |
|---|---|
| Iterate on one slow test | `@Only` on the class — the rest of that side's suite is skipped |
| Park a flaky test in source | `@Disabled` — reviewable in a diff, unlike deleting it |
| Run one test, no source edit | `-Pallay.gametest.tests=<name>` |

The command-line filter overrides both annotations, so it can force a `@Disabled` test to run. `@Disabled` beats `@Only` on the same class. Focus is scoped per side: focusing a client test does not affect the server run.

### A server smoke test worth adopting

The library ships a ready-made one. A three-line subclass gives you a gate that asserts the server reached a running state, its tick loop is advancing, and **no Minecraft client class was loaded into the server JVM** — the automated form of the manual dedicated-server sweep:

```java
@ServerGameTest
public class MyModServerSmokeTest extends ServerSmokeTest {}
```

It has to be your own subclass because the scan only sees your `gametest` sources. Override `runTest(ServerTestContext)` and call `super.runTest(context)` to add your own assertions on top.

### Driving a dev client over MCP

The game-test harness carries an MCP server, the bridge, that lets an agent such as Claude Code drive a running dev client. It stays off until you arm a run:

```sh
./gradlew :fabric:runClient -Pallay.mcp
```

`-Pallay.mcp` stages the relocated harness into `run/mods/` for `runClient` and `runClientAuthenticated` and passes the bridge its settings; `runClientGameTests` gets the same settings on top of its test run. The `NoMod` variants and `runServer` are never armed, and the flag does nothing in a library project or one with game tests turned off. Without the flag, no run changes. The bridge listens on loopback:

```
http://127.0.0.1:25587/mcp
```

Its settings sit beside `screenshots { … }` and, like them, are set once on a multi-loader umbrella:

```kotlin
allay {
    gametest {
        mcp {
            port.set(25587)                // the default; 0 takes any free port
            allowRemoteServers.set(false)  // the default; true lets the agent join non-local servers
        }
    }
}
```

Every request needs a bearer token, which the bridge writes to `{gradleUserHome}/caches/allay/mcp/token` the first time an armed client starts. Like `auth/` beside it, that directory never goes into a CI cache. Launch an armed client once, then register the server once per machine:

```sh
claude mcp add --scope user --transport http minecraft http://127.0.0.1:25587/mcp --header "Authorization: Bearer $(cat ~/.gradle/caches/allay/mcp/token)"
```

A few things worth knowing:

- **The armed run doesn't take the game-test lock**, so a long agent session never holds off `runServerGameTests`. If the port is already in use, the bridge logs it and stays off; the game still starts.
- **The agent sees the same client tests `runClientGameTests` would run**, honouring `@Only` / `@Disabled` but not `-Pallay.gametest.tests`, and compares screenshots against the same goldens.
- **`runClientAuthenticated` with `allowRemoteServers` warns before launch**: an agent connected to that client could join public servers as your real account.
- **Tools your own mod registers** through `META-INF/services` in the `gametest` source set survive the harness's relocation; `gametestShadowJar` merges and relocates service files.

## DSL reference

Every block lives under `allay { … }`. All blocks are optional.

| Block | Purpose |
|---|---|
| `displayName`, `description`, `license`, `authors`, `repository`, `homepage`, `issues` | Mod metadata, written into the active loader's manifest and the [Maven POM](#maven). `license` is an SPDX identifier; the manifests fall back to `All Rights Reserved` when it is unset, the POM leaves it out. A field the source manifest already sets wins over the DSL value. |
| `icon`, `logoFile` | `icon` is the icon path inside the JAR (default `assets/{modId}/icon.png`): Fabric's `icon`, NeoForge's `iconFile`. `logoFile` is the NeoForge / Forge mod-list logo, defaulting to `icon`, for a banner beside a square Fabric icon. |
| `requiredSide` | Which side of a multiplayer connection needs the mod: `"both"` (default), `"server"` (players can join without it) or `"client"` (it works on any server). Forge gets `displayTest = "IGNORE_SERVER_VERSION"` / `"IGNORE_ALL_VERSION"`, so its server list doesn't mark a server incompatible when one side lacks the mod. NeoForge 26.1+ and Fabric have no such check. |
| `archivesSuffix`, `commonSourcesDir`, `publishLoaderOrder` | The per-loader suffix on JAR names (`.set("")` drops it); the shared source directory an umbrella attaches (default `common`); and the umbrella's upload order (default `[forge, neoforge, fabric]`). |
| _(library bundling — no DSL, no properties)_ | Library bundling is consumer-driven through standard Gradle dependency declarations on the literal `libBundle` configuration. The plugin always creates `libBundle`; activation is implicit in whether the consumer declared any deps on it. Each resolved JAR's `(group, artifactId)` defines a library identity at JAR-assembly time, driving per-library Shadow relocation (`{libGroup}.{libId}.*` → `{groupId}.{modId}.{libId}.*`), asset path rewriting, and lang / mixin / class-tweaker fold. Multi-library: any number of libraries can share `libBundle`. |
| `libraryMode()` | Flag that flips this project into "this project IS the library" mode. Disables `populateModResources`, `generateConstants`, and the relocating shadow JAR. |
| `loaderNeutralLibraryMode()` | Library mode for a module whose bytecode is identical on every loader and whose dependencies don't pin one: it publishes a single JAR with no loader axis. The switch itself is `loader_neutral=true` in the subproject's `gradle.properties`; this call only declares it in the build script and does nothing without the property. |
| `constants { put(K, V), putAll(map), setEnabled(b), clear(), className }` | User-defined fields appended to the generated constants class. Supports primitives + Strings. The `className` Property controls the generated class's simple name; default `Constants` on a single-project consumer or umbrella, `{LoaderPascalCase}Constants` (`FabricConstants`, `NeoForgeConstants`, …) on a per-loader subproject under an umbrella so umbrella + loader outputs land in distinct files. |
| `annotations { enabled, entrypoints { enabled }, mixins { enabled }, injectedInterfaces { enabled } }` | Per-feature `Property<Boolean>` toggles for the annotation scanner. Parent enable propagates to children; all-children-off propagates to parent-off. |
| `datagen { enabled, outputDir }` | Loader-neutral data generation. `enabled` (`Property<Boolean>`, default `true`) toggles the `runData` task; `outputDir` (`Property<String>`, default `"src/main/generated"`) is the committed generated-output dir, added to the `main` resources so generated assets are packaged. |
| `gametest { enabled, enableClientTests, enableServerTests, createSourceSet, eula, username, timeoutSeconds, globalTimeoutSeconds, screenshots { … } }` | The [game-test](#game-tests) harness. `enabled` / `enableClientTests` / `enableServerTests` (default `true`) gate the run tasks; `createSourceSet` (default `true`) adds the `gametest` source set and `gametestImplementation`; `eula` (default `false`) must be `true` before client tests run; `username` defaults to `Player0`; `timeoutSeconds` (default 300) bounds each test and `globalTimeoutSeconds` (default 1200) the whole run. `screenshots { enabled, windowWidth, windowHeight, guiScale, channelTolerance, maxDiffPercent, goldensDir }` sets the golden-image capture size (default 854×480 at GUI scale 2) and comparison tolerances; changing the capture size invalidates existing goldens. |
| `modrinth { projectId, dependencies { required/optional/incompatible/embedded } }` | Modrinth project identity + dependency relations. `projectId` accepts either a slug or a Base62 ID. |
| `curseforge { projectId, dependencies { … } }` | Same shape as `modrinth`, but `projectId` is a numeric `Integer` (CurseForge's API doesn't accept slugs). |
| `release { minecraftVersions(…), gameVersions, loaders, environments, changelog(…), changelogFile, changelogDir, descriptionFile, versionType, sourcesJar }` | Per-version metadata for the mod-hosting workflows. **`minecraftVersions("26.1".."26.1.2")`** declares the compatible MC span — expanded against the Mojang manifest to every release in the window (`26.1`, `26.1.1`, `26.1.2`); an explicit `gameVersions` list overrides it; default `[minecraft_version]`. **`loaders`** is the platform compatibility field only (Modrinth `loaders[]` / CF modloader slugs), default the active loader — e.g. `loaders.set(listOf("fabric", "quilt"))` to advertise a Fabric build as Quilt-compatible; it does **not** change the version name/slug/artifact. **`environments`** is CurseForge's Environment tag (`client` / `server`), default both — CF rejects an upload carrying neither (`errorCode 1021`), so narrow it only for a genuinely side-specific mod. **Changelog** (highest precedence first): `changelog("Fixed X", "Added Y")` inline bullets → `changelogFile` → `changelogDir` (auto-picks `{dir}/{mod_version}.md`, also tries `.markdown`/`.txt`/no-ext); file contents are read at task time. `versionType` inferred from `-alpha` / `-beta` when unset. **`sourcesJar`** (default `false`) attaches the sources JAR as a download on the **Modrinth / CurseForge** upload; the **Maven** publication (`publishLocal` / `publishRelease`) **always** includes a sources JAR regardless, so most mods leave this off (sources to Maven only). |

## Plugin-defined annotations

Available under `me.roundaround.allay.api.*`. Shipped as a separate `:api` classifier on the plugin artifact so consumer code compiles against them without pulling the full plugin classpath.

| Annotation | Targets | Purpose |
|---|---|---|
| `@Entrypoint(value)` | `TYPE` / `METHOD` / `FIELD` | Marks a class, static method, or static field as a loader entrypoint. Constants: `MAIN`, `CLIENT`, `SERVER`, `PRE_LAUNCH`, `MOD_MENU`. Fabric-only — NeoForge/Forge use FML's own `@Mod` discovery. |
| `@MixinEnv(value)` | `TYPE` (mixin classes) | Pin a mixin to a specific environment regardless of what its target's loader-side `@Environment` says. Enum: `COMMON`, `CLIENT`, `SERVER`. |
| `@InjectedInterface` | `TYPE` (interfaces only) | Mark an interface as a candidate for injection into game classes via the `updateInterfaceInjections` source-tree task. |
| `@DataGen` | `TYPE` (data-gen providers) | Marker (no elements). Marks a data-generation provider for the loader-neutral `runData` task. The class needs a public no-arg constructor and must implement `me.roundaround.trove.datagen.AllayDataGenerator` (from the `trove-datagen` library, not this `:api` JAR). Build-time only — never emitted into any loader manifest. |

The game-test annotations — `@ServerGameTest`, `@ClientGameTest`, `@IntegrationGameTest`, `@Only`, `@Disabled` — live in `me.roundaround.allay.api.gametest`; see [Game tests](#game-tests).

## Per-loader notes

| Loader | Manifest path | Add-on properties honored |
|---|---|---|
| `fabric` | `fabric.mod.json` (JSON) | `fabric_version`, `mod_menu_version` |
| `neoforge` | `META-INF/neoforge.mods.toml` (TOML) | (loader-bundled API, no add-on properties) |
| `forge` | `META-INF/mods.toml` (TOML) | (loader-bundled API, no add-on properties) |

The active loader's launcher coordinate, official Maven repo, mod-manifest format, run-config main class + program args, and JUnit testing harness are all dispatched from a single `LoaderProfile` enum.

For project layout, shared `common/` source, runtime loader dispatch, and turning a loader on or off, see [§ Multi-loader projects](#multi-loader-projects).

## Public task surface

Every task Allay registers under one of its seven `allay *` groups. Chain tasks the dependency graph runs on your behalf (`fetchGameJars`, `mergeMinecraftJars`, `linemapGameJar*`, `gametestShadowJar`, …) stay ungrouped by design and are listed by `./gradlew tasks --all`.

| Task | Purpose |
|---|---|
| `allaySetup` | **The post-clone bootstrap.** Resolves `latest` sentinels, patches the game JARs, generates patched sources, prepares the dev world. Run after cloning and after every `minecraft_version` change; every other task assumes it has run. |
| `allayResolveVersions` | Fetch the current stable loader / Fabric API / ModMenu versions from the canonical mavens into the per-user version cache (`{gradleUserHome}/caches/allay/versions/{mc}.json`) and the root project's committed `gradle/allay-versions.json` lockfile (skipped for `--mc` previews of another version). Required after a `minecraft_version` change when using `latest` sentinels, and the fix for a "version cache has no value for this field" failure. Registered before the disabled / umbrella early-returns, so it is reachable from any project. |
| `patchGameJarForInjection` | Patch the joined Minecraft JAR with the consumer's interface injections + class tweaker directives. The result is what the consumer compiles against. Folded into `allaySetup`. |
| `genPatchedGameSources` | Generate the matching patched **sources** JAR, so the IDE attaches real sources to the patched game JAR. Folded into `allaySetup`. |
| `bootstrapLoaderSubprojects` | Scaffold `fabric/` / `neoforge/` / `forge/` subproject dirs for a multi-loader build. Registered on the root project only. |
| `scanGameTests` | ASM-scan the gametest source set for `@ClientGameTest` / `@ServerGameTest` / `@IntegrationGameTest` and write `tests.json`. Runs as a dependency of the game-test tasks; invoke it directly to see what the scanner actually discovered when a test isn't running. |
| `runIntegrationTests` | **Experimental.** Two-process run: boots a background dedicated server and drives it from a real client, for `@IntegrationGameTest` classes. The launch is config-verified but has not been run end-to-end; treat it as unfinished. |
| `prepareDevWorld` | Initialize `{projectDir}/run/` with `options.txt` + `eula.txt`. |
| `generateConstants` | Emit `Constants.java` into the main source set. |
| `processAnnotations` | ASM scan of compiled bytecode for `@Entrypoint` / `@Mixin` / `@MixinEnv` / `@InjectedInterface`. Output → `build/allay/annotations/out.json`. |
| `populateModResources` | Lang merge + mixin config generation + active-loader manifest patching. Folded into `processResources` with `INCLUDE` duplicates strategy. Disabled in library mode. |
| `updateInterfaceInjections` | Scan source files (no compilation needed) for `@InjectedInterface` + `@Mixin` and write resolved entries into the source mod manifest. Developer-invoked. |
| `runClient` | Dev client launch (`JavaExec`). Per-loader main class + `--launchTarget` arg from `LoaderProfile`. Placeholder identity (`--username Player --accessToken 0`). With `-Pallay.mcp`, also stages the game-test harness with its MCP bridge armed (see [§ Driving a dev client over MCP](#driving-a-dev-client-over-mcp)). |
| `runServer` | Real **dedicated** server off a client-stripped JAR — Fabric runs `KnotServer` against the vanilla `server.jar`; NeoForge / Forge install + parse the loader's own `--installServer` track (`installProductionLoaderServer` → `parseServerArgs`). Reproduces server-only code paths (and crashes) that a client run with `--nogui` would mask. |
| `runClientAuthenticated` | Sibling client `JavaExec` that substitutes a real Microsoft / Mojang account identity at task-execution time. Loader-agnostic — registered on every loader. Fails loud with "run `:allayLogin` first" if no credentials are cached. IDE configs emit as Gradle-task wrappers (IntelliJ `GradleRunConfiguration`, Eclipse Buildship launch) so token refresh runs at task time. VS Code launch.json skips the wrapper (use the integrated terminal or vscode-gradle's task picker). |
| `runClientNoMod` / `runServerNoMod` | `runClient` / `runServer` WITHOUT the consumer's mod loaded — prunes any jar a prior run staged into `run/mods/`. For A/B repros (is the bug the mod's or the loader's/vanilla's?). |
| `runClientNoModAuthenticated` | `runClientNoMod` launched with the cached Microsoft account. |
| `runClientGameTests` / `runServerGameTests` | Run the `@ClientGameTest` / `@ServerGameTest` harness (registered on non-library consumers; the run discovers and executes the annotated test classes). |
| `runData` | Loader-neutral data generation. Launches trove-datagen's `DatagenLauncher` (a vanilla `net.minecraft.data` launcher) against the raw client JAR + Mojang libs + consumer classes + unrelocated `libBundle` — no loader, no launch profile — running every `@DataGen` provider. Writes into `datagen.outputDir` (default committed `src/main/generated`). Disabled when `datagen.enabled = false`. |
| `allayVerifyDerivedVersions` | Assert that every Minecraft-coupled value this build emitted matches what the targeted version's own metadata says: `pack.mcmeta`'s `pack_format` / `min_format` / `max_format` against the client jar's `version.json`, and the manifest's Minecraft dependency against the rule "admits the version built against, excludes the next Minecraft line". Also fails when Allay configured no loader chain at all — with `loader_version=latest` and an empty version cache Allay degrades to java-library-only, and without this a build can report success having produced nothing loader-shaped. Writes `build/allay/verify/derived-versions.txt`. Disabled in library mode. Drive it per (MC × loader) cell against [`testProjects/compat-canary/`](testProjects/compat-canary/). |
| `allayLogin` / `allayLogout` / `allayWhoami` | Manage the cached Microsoft / Mojang credentials at `{gradleUserHome}/caches/allay/auth/credentials.json` — a single login per machine serves every Allay project. `allayLogin` runs the OAuth 2.0 Device Authorization Grant flow interactively from stdout (open URL, enter code, sign in); `allayLogout` clears the cache; `allayWhoami` prints the cached identity + token expiry windows. |
| `generateRunConfigs` | Emit IDE run configurations (IntelliJ `.idea/runConfigurations/{name}.xml`, Eclipse `.eclipse/launches/{name}.launch`, VS Code `.vscode/launch.json` entries) for every Allay-registered run. Marker-based merge: a `<!-- allay:managed -->` comment (or `"_allay": "managed"` JSON field) tags Allay-owned files; remove the marker to take ownership and Allay leaves the file alone afterwards. Per-IDE detection at task time — only the `.idea/` / `.project` / `.vscode/` markers that exist drive emission. The authenticated sibling emits as a Gradle-task wrapper. |
| `publishToModrinth` / `publishToCurseForge` | Workflow 1 — upload the current build's JAR(s) + version metadata. The version title is `"{mod_version} for {mcRange} {Loader}"` (e.g. `2.0.1 for 26.1-26.1.2 Fabric`, from `release.minecraftVersions`); the Modrinth `version_number` slug is `"{mod_version}+{minecraft_version}-{loader}"` (loader-distinct so all loaders coexist in one project). Skipped when `projectId` is unset; fails with a clear "missing credential" message when `projectId` is set but the token isn't. Pass **`--preview`** for a dry run that prints the fully resolved metadata (title, version, game-versions, loaders, environments, files, deps, changelog) in a boxed layout and uploads nothing — no token or network needed. |
| `updateModrinthCompatibility` / `updateCurseForgeCompatibility` / `updateCompatibility` | Workflow 2 — patch an already-published version's game-version and loader lists. The umbrella applies the change to every configured platform (narrow with `--platform=modrinth\|curseforge\|all`); the per-host tasks scope to one. CLI options: `--add-version`, `--remove-version`, `--replace`, `--add-loader`, `--remove-loader`, `--target-version`, `--preview`. **Modrinth** reads the existing lists and merges (add/remove/replace for game versions; add/remove for loaders — `--replace` never touches loaders). **CurseForge** has no read endpoint, so it can only *set* the full mixed array: the MC list from `--add-version` (always a replace) plus the build's configured loader/environment slugs ∪ `--add-loader` ∖ `--remove-loader`; `--remove-version` is unsupported (warned) and an empty MC set is refused rather than silently cleared — best-effort, API failures warn. Does not depend on `assemble`. |
| `renderDescriptions` | Workflow 3, offline — renders the description source to one paste-ready file per platform (`build/release/modrinth-description.md`, `build/release/curseforge-description.md`) and stops. No credentials, no network, no `assemble`. This is the task to run when the goal is a clean file to paste into a web form, which is the only route CurseForge offers. A real cacheable transform, so an unchanged source is `UP-TO-DATE`. |
| `updateModrinthDescription` / `updateCurseForgeDescription` / `updateDescription` | Workflow 3 — refresh project body from `release.descriptionFile` (else `DESCRIPTION.md`, else `README.md`, each tried in this project then the root). Token expansion + `<!-- modpage:hide -->` / `<!-- modpage:keep -->` trim markers + `<!-- modrinth:only -->` / `<!-- curseforge:hide -->` host scopes + the CurseForge flavor downgrade; `${MOD_NAME}` resolves to `allay.displayName` (else `mod_id`). **Modrinth** uploads via `PATCH /project/{id}`; **CurseForge** has no project-body endpoint, so it stops at the rendered file. Both write their rendered body to `build/release/{host}-description.md` every run. `--preview` prints the post-pipeline body without uploading or writing. The umbrella `updateDescription` is a `dependsOn` aggregator over the two per-host tasks. Does not depend on `assemble`. |
| `publishMod` | Chains workflows 1 + 3 across all configured platforms. Depends on `assemble`. **From an umbrella root** it runs in every loader subproject (Gradle task-name matching), so `./gradlew publishMod` publishes Fabric + NeoForge + Forge in one command — and the per-loader uploads are sequenced by `allay.publishLoaderOrder` (default `[forge, neoforge, fabric]`, so Fabric uploads last and shows up as the newest version). Same ordering applies to a bare `./gradlew publishToModrinth` / `publishToCurseForge` from the root. |
| `publishLocal` / `publishRelease` | Aliases for `publishMavenPublicationToMavenLocal` and `publishMavenPublicationTo{releaseMavenName}Repository`. `publishRelease` is only registered when `releaseMavenUrl` and both `releaseMavenUser` / `releaseMavenPass` are set. |
| `openMavenLocalRepo` | Open the consumer's Maven Local artifact directory in the OS file explorer. |
| `cleanGameArtifacts` | Wipe the per-Gradle-user-home game cache (`{gradleHome}/caches/allay/game/`). |
| `cleanAllayCache` | Wipe the per-project Allay cache (`{projectDir}/.gradle/allay/`). |
| `deleteCachedPlugin` | Wipe Allay's own artifacts AND the active library's group dir from Gradle's global module cache. |

Standard tasks Allay reconfigures: `processResources` (folds in `populateModResources` output), `jar` (bundles `LICENSE` as `LICENSE_{modId}` + `Allay-Plugin-Version` manifest attribute; disabled when shaded JAR is active), `assemble` (depends on the shaded JAR when bundling is active), `compileJava` (lazy `srcDir` on the generated-sources tasks), `test` (JUnit Platform + working dir = `run/` when `init_loader_testing=true`).

## Property surface

Required (consumer's `gradle.properties`):

```properties
group_id=com.example
mod_id=yourmod
mod_version=0.1.0
minecraft_version=26.1
loader_version=latest
```

`loader_version`, `fabric_version` and `mod_menu_version` accept `latest`; see [`gradle.properties`](#gradleproperties) for how it resolves. In a multi-loader project each property is read from the subproject's `gradle.properties` first and the root's second; see [Multi-loader projects](#multi-loader-projects) for which file each belongs in.

Common optional knobs:

| Property | Default | Use |
|---|---|---|
| `loader` | `"fabric"` | `fabric` \| `neoforge` \| `forge` |
| `allay_disabled` | `false` | Opt this subproject out of Allay entirely |
| `loader_neutral` | `false` | Build this library subproject with no loader axis; see `loaderNeutralLibraryMode()` in the [DSL reference](#dsl-reference) |
| `allay_plugin_maven_local` | `false` | Resolve Allay's own api artifact (`me.roundaround:allay:…:api`, on every `compileOnly`) from an exclusive Maven Local instead of your repositories — for developing Allay itself. When `false`, the repository serving it is whatever your build declares (see the `settings.gradle.kts` recipe above and the `exclusiveContent` note below). |
| `allay_plugin_snapshot` | `false` | With Maven Local off, compile against the `-SNAPSHOT` of the applied plugin version instead of the exact release. |
| `java_version` | `25` | `--release` target for `JavaCompile` |
| `fabric_version` | *(unset)* | Adds `net.fabricmc.fabric-api:fabric-api` (Fabric only). Accepts the literal `latest` to pull the curated value for the current `minecraft_version`. |
| `mod_menu_version` | *(unset)* | Adds ModMenu (Fabric only). Accepts `latest` — same shape as `fabric_version`. |
| `init_loader_testing` | `false` | Wires the loader's JUnit harness + flips `test` to JUnit Platform |
| `releaseMavenUser` / `releaseMavenPass` | *(unset)* | When BOTH set (with `releaseMavenUrl`), registers the release repository and `publishRelease`. `publishLocal` needs no credentials. |
| `releaseMavenName` / `releaseMavenUrl` | `"ReleaseMaven"` / *(unset)* | When URL is set, registers a release Maven (resolution + publish) under the configured name. Without the URL, no release repo is added — the plugin no longer ships with a single-tenant default. Note this only affects *dependency* resolution inside Allay-applied projects; a repository your build needs at plugin-resolution time still belongs in `settings.gradle.kts`, and a repository only some dependencies should come from is better declared in the consumer's own `repositories { … }` block with an `exclusiveContent` filter. |
| `modrinth_token` / `curseforge_token` | *(unset)* | Required for the corresponding mod-hosting workflows. Recommend storing in `~/.gradle/gradle.properties`. |

## Troubleshooting

| Symptom | Cause |
|---|---|
| `loader_version=latest requested … but the version cache has no value` | The per-user cache has nothing for this `minecraft_version`. Run `allayResolveVersions`. If the project fails at plugin-apply so you cannot run it there, run it from any other Allay project — the cache is per-user and shared. |
| Server dies with `Couldn't find Minecraft server thread` | Almost always the EULA, ~20 lines further up in the log. `prepareDevWorld` writes `eula=true`, and every run task depends on it — but a hand-edited or server-written `eula=false` will not be corrected. Delete `run/eula.txt` and re-run. |
| `@Mixin target … was not found` storm on a dedicated server | A client-targeting mixin leaked into the common bucket. Allay infers a mixin's environment from its targets; add `@MixinEnv(CLIENT)` where the target is common but the logic is not. |
| Mixins apply on one loader and not another | Expected, and the reason `runServerGameTests` exists per loader. Injection points and lambda shapes differ between loader-patched jars. |
| Golden screenshot test refuses to run | `stabilizeForScreenshots` aborts when the compositor returns a framebuffer bigger than requested — HiDPI or fractional display scaling. Not a loader problem: it fails identically everywhere. Use an unscaled display. |
| A build re-configures once after a fresh checkout | Known and bounded. The patched-game JAR is a resolved dependency whose content genuinely changes on first build; run 3 onward reuses the configuration cache. |

## Test projects

`testProjects/` holds three small fixtures that exercise Allay's contract end to end. They are **not templates** — they pin an older Minecraft version deliberately, and CI plus [`scripts/maintainer-smoke.md`](scripts/maintainer-smoke.md) drive them. To start a real mod, copy [`examplemod`](https://github.com/Roundaround/mc-examplemod).

- [`testProjects/compat-canary/`](testProjects/compat-canary/) — the smallest consumer that still runs the version-derived pipeline; built once per supported (MC × loader) cell and checked with `allayVerifyDerivedVersions`.
- [`testProjects/sample-library/`](testProjects/sample-library/) — `libraryMode()` and the per-library `@InjectedInterface` source pattern.
- [`testProjects/sample-consumer/`](testProjects/sample-consumer/) — the broad DSL surface: annotations, modrinth/curseforge config, constants generation, class tweakers. Library bundling shown commented-out.

To drive one:

```sh
# From the repo root: publish the in-development plugin to your Maven Local first.
./gradlew :plugin:publishToMavenLocal

# Then:
./gradlew -p testProjects/sample-consumer help --configuration-cache --warning-mode=fail
```

## Building from source

```sh
./gradlew build --configuration-cache --warning-mode=fail
```

Runs the unit and functional test suites. To publish to your local Maven for use in another project:

```sh
./gradlew :plugin:publishToMavenLocal
```

## Documentation

- [`CHANGELOG.md`](CHANGELOG.md) — what changed in each release.
- [`CLAUDE.md`](CLAUDE.md) — repo rules + workflow conventions for AI-assisted contributions.
- [`scripts/maintainer-smoke.md`](scripts/maintainer-smoke.md) — runbook for the end-to-end smoke tests that don't run in CI (real Mojang downloads, hash-mismatch corruption, real platform-publish dry runs).
