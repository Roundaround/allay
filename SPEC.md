# Allay — Specification

**Allay** is a Gradle plugin for Minecraft mod development. It provides project
bootstrapping, annotation-driven mod metadata, build-time constants, library
bundling, Maven and mod-hosting-platform publishing, and dev-loop ergonomics out
of one cohesive package. Allay does not apply any other mod-toolchain plugin
beneath itself (no Loom, no ForgeGradle, no ModDevGradle, no Architectury-style
composition); instead, Allay re-implements every piece of dev-time toolchain
those plugins collectively provide, end to end.

This document is the design contract for Allay: every responsibility, behavior,
configuration-surface element, and custom task the plugin provides. It is written so
the plugin can be re-implemented loader-by-loader without losing fidelity to the
consumer-facing surface.

### Target game version: Minecraft 26.1+

Allay targets **Minecraft 26.1 and later only**. Beginning with that version, Mojang
ships the game with non-obfuscated names and an officially-published mappings artifact,
so a Minecraft mod toolchain no longer needs to perform deobfuscation, intermediary-
name translation, or post-build remapping. Several consequences flow from this
assumption and are baked into the rest of this specification:

- **No mappings configuration.** There is no Yarn/intermediary/Mojmap selector in the
  DSL or `gradle.properties`, no mapping-version property, and no mappings dependency
  added to any configuration. Allay consumes Mojang's own names directly.
- **No deobfuscation step.** Project source code, mixin targets, and reflective lookups
  all reference real Mojang class/field/method names. Allay's bytecode scanner reads
  those names verbatim — there is no name-translation layer between what is written
  and what runs.
- **No remap-jar task.** The published JAR is the compiled JAR; there is no separate
  remap step, no `remapJar`/`remapSourcesJar` pair, and no obfuscation classifier.
- **No intermediary publication.** Published artifacts use a single set of named
  names. There is no `:mappings` classifier, `:intermediary` classifier, or any
  other mappings-namespace artifact.
- **No mapping-aware caches to clean.** "Clean" tasks deal only with Allay's per-project
  cache and its game-artifact cache; there are no per-mappings-namespace caches to
  reason about.

A re-implementation targeting an older game version would need to reintroduce all of
the above, but a re-implementation that also targets 26.1+ should preserve this
simplification.

### Architectural commitments

Two architectural rules are core to Allay's design and are referenced throughout the
rest of this spec:

1. **No upstream mod-toolchain plugin.** Allay applies no Gradle plugins beyond stock
   Gradle (`java-library`, `maven-publish`) and the shading plugin. **This is a rule
   about plugin dependencies, not about the functionality those plugins provide.**
   Game-artifact resolution, asset provisioning, native-library extraction,
   run-configuration generation, **loader source-patch application, runtime
   classpath layering, dev-mode access-transformer pipeline, and every other piece
   of the dev-time toolchain a mod project requires** are all implemented inside
   Allay itself (see §5.15, §5.16, and §5.20). The goal is no Architectury-style
   composition of Loom + ForgeGradle + ModDevGradle plugins under Allay's coordination
   — but Allay must replicate whatever they each do to make a dev run launch.
   Concretely: stripping a coremod or environmentally side-stepping a loader's own
   patches is NOT "avoiding the upstream toolchain"; it's avoiding the work the
   toolchain was doing. The correct response when a dev-launch path requires
   Loom-style or ForgeGradle-style or ModDevGradle-style functionality is to land
   the equivalent task in Allay, not to bypass the requirement. This rule
   eliminates the coupling to those plugins while keeping Allay accountable for
   every piece of dev-time infrastructure they collectively provide.
2. **All work happens in tasks; configuration time only registers them.** Every
   operation that produces files, opens JARs, downloads artifacts, or otherwise reads
   inputs is implemented as a Gradle task with explicit `@Input`/`@InputFiles`/
   `@OutputDirectory`/`@OutputFile` declarations. Configuration time does nothing more
   than register tasks, wire dependencies, and set up lazy `Provider`s. Allay is
   configuration-cache compatible by construction; CI runs with `--configuration-cache`
   enabled and any configuration-time I/O is a regression.

## 1. Goals and Non-Goals

### 1.1. Goals

- **Self-contained toolchain.** Allay owns the full mod-development pipeline directly:
  game-artifact resolution from Mojang's manifests, asset and native-library
  provisioning, run-configuration generation, loader source-patch application
  (NeoForge / Forge ship patches that turn vanilla MC into a runnable
  mod-loading host; Allay applies them in-house instead of delegating to
  ModDevGradle / ForgeGradle), runtime classpath layering for each loader's
  module / classloader contract, dev-mode access-transformer handling, and
  per-build caching. No upstream mod-toolchain plugin is applied or required —
  but every dev-time capability those plugins offer is reproduced inside Allay.
- **Project bootstrapping.** Pre-configure all the standard plugins, repositories,
  and dependencies that a Minecraft mod project needs, so an empty `build.gradle.kts`
  plus a small set of `gradle.properties` is enough to produce a working dev environment.
- **Convention over configuration.** A consumer mod project that follows the project's
  conventions should not need to declare any tasks, source sets, or dependency wiring
  of its own. All of this is provided by the plugin and overridable per-project via
  the DSL.
- **Configuration-cache compatibility by construction.** Every operation that produces
  files or reads inputs is implemented as a task. Configuration time only registers
  tasks and wires lazy providers — never opens JARs, never substitutes templates,
  never downloads. The plugin is fully compatible with `--configuration-cache`.
- **Annotation-driven mod metadata.** Auto-register loader entrypoints, mixin classes,
  and injected interfaces by scanning compiled bytecode for plugin-defined annotations.
  Generate or augment loader metadata files (mod manifest, mixin config files)
  accordingly.
- **Build-time constants.** Generate a `Constants` class into the consumer mod's
  source set so that group ID, mod ID, version, target game version, and
  user-defined values are accessible from mod code as compile-time constants.
- **Library mode.** When the consumer project *is* the shared library this plugin
  would otherwise pull in, the plugin must reduce its own surface area (skip resource
  population, skip constants generation, etc.).
- **Library bundling.** When the consumer project depends on the shared library, the
  plugin must transparently fold the library's resources and lang entries into the
  consumer mod, and at JAR-time relocate the shared package into a consumer-private
  package to avoid conflicts between mods that bundle different versions.
- **Publishing.** When credentials are configured, set up Maven publication
  automatically, including the primary JAR and sources jar.
- **Mod hosting platform publishing.** When credentials are configured, upload built
  artifacts to public mod hosting platforms (Modrinth and CurseForge), update the
  game-version compatibility of already-published versions retroactively, and refresh
  the project page description from a markdown source — so the user's manual
  "publish-to-self-hosted-Maven, download, test, then click through each platform's
  UI" loop is replaced with a single Gradle invocation per workflow.
- **Dev-loop ergonomics.** Provide tasks that prepare a usable dev world, integrate
  with a developer-login launch profile, and clean caches when something goes wrong.
- **First-class multi-loader support.** All major Minecraft mod loaders — Fabric,
  NeoForge, Forge — are first-class targets.
  Because Minecraft 26.1+ ships official mappings, there is no obfuscation gap
  between loaders and the per-loader differences reduce to mod-manifest format,
  launcher entry point, optional add-on conventions, and per-loader Maven repos —
  all of which Allay encodes in a single `LoaderProfile` catalog. One Allay-applied
  project still equals one loader; multi-loader mods are structured as multi-
  subproject Gradle builds with one Allay subproject per loader (`fabric/`,
  `neoforge/`, `forge/`, plus an optional `common/` for shared code). The
  `common/` folder is conventional, not magical: each loader subproject opts in
  by adding `sourceSets.main.{java,resources}.srcDir("../common/src/main/{java,resources}")`
  to its own `build.gradle.kts`, and the code is compiled once per loader. Runtime
  per-loader dispatch (e.g. "ask which loader I'm running on") is the stock Java
  SPI pattern — `ServiceLoader` against an interface declared in `common/`, with
  each loader subproject shipping its own `META-INF/services/<fqn>` entry — and
  lives entirely outside Allay's surface. Subprojects can be temporarily quiesced
  via `allay_disabled=true` so that a loader lagging behind on Minecraft updates
  doesn't block builds of the loader subprojects that have caught up.

### 1.2. Non-Goals

- **The plugin does not perform mappings, deobfuscation, or remapping of any kind.**
  Because Minecraft 26.1+ ships with non-obfuscated names, there is nothing to
  deobfuscate and nothing to remap. The plugin does not generate, consume, ship, or
  translate between mappings namespaces; it does not register a `remapJar` task or any
  equivalent. A re-implementation for older game versions would need to add these
  capabilities back.
- The plugin does not aim to be a generic "build any Minecraft mod" framework. It
  encodes Roundaround's project conventions: a single `me.roundaround` library is its
  preferred bundling target, a single shared Maven repository is its preferred publish
  destination, and JetBrains annotations are always available.
- The plugin does not support multi-loader cross-compilation in a single Gradle
  project (one Allay-applied project = one loader). Multi-loader mods are
  structured as multi-subproject Gradle builds with one Allay subproject per
  loader; shared code lives in a `common/` subproject (or wherever the consumer
  prefers) and is brought into each loader subproject via standard inter-project
  source-set wiring. The loader axis isn't a "cross-compile from one source set"
  feature; it's a "structure your build as N parallel single-loader projects"
  pattern.
- The plugin does not support Minecraft versions older than 26.1.
- The plugin does not replace the *loader* (Fabric Loader, NeoForge, etc.). It replaces
  the *toolchain*. Consumer mods still ship for whichever loader they target; Allay's
  job is to provide the dev-time environment, build pipeline, and publishing
  machinery around that loader.

---

## 2. Plugin Identity and Lifecycle

- **Plugin ID:** `me.roundaround.allay`
- **Group:** `me.roundaround`
- **Artifact ID:** `allay`
- **DSL extension name:** `allay`
- **Task groups:** user-facing tasks land under one of five sub-groups, all
  prefixed `allay ` so they cluster in IDE Gradle views: `allay run` (game
  launchers), `allay auth` (Microsoft account), `allay publishing` (Maven +
  mod hosting), `allay setup` (scaffolding / one-shot regeneration), and
  `allay cleanup` (cache wipes). Background tasks that run only via the
  dependency chain (`fetchGameJars`, `genGameSources`, `populateModResources`,
  etc.) intentionally have no group set, so they fall into the IDE's "other
  tasks" bucket and stay out of the way. Canonical names live in
  `AllayTaskGroups`; new tasks pick the matching constant rather than a fresh
  literal. There are no upstream-toolchain task groups since there is no
  upstream toolchain.

### 2.1. Application

When applied, Allay:

1. Logs its own version at lifecycle level. After project evaluation, also logs the
   `libBundle` configuration's declared-dep count — `libBundle: (none)` when empty,
   `libBundle: N declared dep(s)` otherwise. Per-library detail (which libraries,
   which versions) is intentionally not logged at this stage — that would force
   eager dependency resolution at afterEvaluate, breaking the
   "configuration-time stays I/O-free" architectural commitment.
2. Applies the stock Gradle plugins it requires: `java-library`, the shading/relocation
   plugin, and (conditionally, when Maven credentials are set) `maven-publish`. **No
   upstream mod-toolchain plugin is applied** — Allay performs every responsibility
   such a toolchain would historically have provided (see §5.15 and §5.16).
3. Registers all extensions (§4) and all custom tasks (§6). All work that produces
   files, opens JARs, or downloads artifacts is performed by tasks at execution time,
   not at this stage.
4. Wires lazy `Provider`s for any value derived from project properties so tasks can
   read them at execution time. Configuration time itself reads no properties whose
   values would invalidate the configuration cache.

Application produces a fully functional build with `--configuration-cache` enabled.
There is no `afterEvaluate`-time JAR opening, no extraction-time string substitution,
and no eager dependency resolution. Operations that depend on resolved values defer
to task execution.

### 2.2. Configurators

Internally Allay is composed of independent **configurators**, each whose sole
responsibility is to register tasks, extensions, dependencies, and lazy providers.
Configurators do not perform I/O, do not open JARs, and do not realize task inputs at
configuration time.

A configurator exposes a single `apply(Project)` hook. Within that hook, configurators
may:

- Apply stock Gradle plugins.
- Create extensions (§4).
- Register tasks via `TaskContainer.register(...)`.
- Wire dependencies between tasks via `TaskProvider`s.
- Add `srcDir`s pointing at task outputs (e.g. `srcDir(generateConstants)`), letting
  Gradle establish the implicit dependency lazily.
- Register repositories and dependency notations.
- Configure publishing publications.

The configurators in the current implementation are:

- **CorePluginsConfigurator** — applies `java-library`, the shading plugin, and
  (conditionally) `maven-publish`.
- **ExtensionsConfigurator** — registers the `allay { … }` DSL.
- **CompilationConfigurator** — sets group/version/archive name, configures Java
  compile options, registers required Maven repositories, and adds base + optional
  dependencies (game, loader, plugin API, JetBrains annotations, optional Fabric API,
  optional ModMenu).
- **GameArtifactConfigurator** — registers Allay's Mojang artifact-resolution task
  graph (§5.15) and wires its outputs onto the `minecraft` configuration.
- **RunConfigConfigurator** — registers Allay's run-configuration generation tasks
  (§5.16).
- **DatagenConfigurator** — registers the loader-neutral `runData` data-generation
  task (§5.21) and adds the committed generated-output dir to the main resources.
  Registered immediately after `RunConfigConfigurator`, so it is skipped along with
  the rest of the per-loader pipeline in umbrella / disabled / loader-neutral-library
  modes.
- **TaskConfigurator** — registers and wires every other custom task (§6).
- **PublishingConfigurator** — wires the `maven` publication.
- **ConstantsConfigurator** — registers the `generateConstants` task and adds its
  output directory to the main source set via `srcDir(taskProvider)`. The task
  itself runs at execution time and writes its output file then.
- **LibraryBundleConfigurator** — when the shared library is requested, declares the
  binary JAR dependencies on the literal `libBundle` configuration (AL-002 — was
  `{libId}Bundle`) that Shadow consumes, and registers task wiring so
  `processAnnotations` and `populateModResources` see the bundled JARs as inputs.
  No source or resource files are extracted into the consumer's source set, and no
  JAR is opened at configuration time.

A re-implementation does not need to preserve this exact decomposition, but the same
work must happen and the same configuration-time discipline must be respected.

---

## 3. Required and Optional Project Properties

The plugin reads these from `gradle.properties` (or any other property source). Required
properties have no default and must be present.

#### Resolution order

Each property is resolved in this order — first non-null wins:

1. **Subproject `gradle.properties`** — `{projectDir}/gradle.properties` if it exists. The more specific (subproject) source wins over the broader (root) source, mirroring Gradle's own `findProperty` resolution. Read via a configuration-cache-friendly `ValueSource` so the file is registered as a fingerprinted CC input and edits invalidate the cache cleanly.
2. **Gradle properties** — root `gradle.properties`, `~/.gradle/gradle.properties`, `-P` CLI flags, `org.gradle.project.<name>`/`ORG_GRADLE_PROJECT_<name>` system properties / env vars.

This split is bidirectional — *any* property can live in either source — and the right placement depends on the project shape:

- **Multi-loader consumer mod** (one mod published as fabric/, neoforge/, forge/ JARs of the same mod identity — see `examplemod/`). Shared keys belong in the root `gradle.properties`: `group_id`, `mod_id`, `mod_version`, `minecraft_version`, `library_id`. Per-loader `gradle.properties` carries only what genuinely differs: `loader`, `loader_version`, and loader-specific add-on versions like `fabric_version` / `mod_menu_version` (Fabric-only, see §3.2). Eliminates ~N×duplicate-key copies across N loader subprojects.
- **Multi-subproject library** (one Allay subproject per `(module × loader)` pair — see `trove/`). Each subproject is a distinct publishable artifact, so per-subproject `mod_id` / `loader_version` in each subproject's own `gradle.properties` is correct. Shared values like `group_id` / `mod_version` / `minecraft_version` still live once at the root.

A subproject without its own `gradle.properties` still sees every root-set value through the Gradle-properties fallback. The `BootstrapLoaderSubprojectsTask` (umbrella scaffolding) emits each per-loader `gradle.properties` with only `loader=…` set, on the assumption that the consumer-mod shape is the common case.

### 3.1. Required

| Property | Purpose |
|---|---|
| `group_id` | Java group ID for the consumer mod. Used as the project group, the package prefix for generated `Constants`, and the publication's groupId. |
| `mod_id` | The mod's ID. Used as the archive base name, the publication's artifactId, the asset namespace, and the package suffix for generated `Constants`. |
| `mod_version` | The mod's version (without game-version suffix). |
| `minecraft_version` | The targeted game version, used to compose the full artifact version (`{mod_version}+{minecraft_version}`) and to fill in mod metadata dependency ranges. |
| `loader_version` | The version of the mod loader the project targets (Fabric Loader for `loader=fabric`, NeoForge for `loader=neoforge`, Forge for `loader=forge`). Also accepts the literal `latest` (AL-010 — see §3.3). **Not required when `loader_neutral=true`** (TR-003 loader-neutral library mode — see §4.5). |

### 3.2. Optional

| Property | Default | Purpose |
|---|---|---|
| `loader` | `"fabric"` | Active loader for this project. One of `"fabric"`, `"neoforge"`, `"forge"`. Drives per-loader Maven repo selection, launcher coordinates, run config main classes, manifest format, and which optional add-on properties are consulted. |
| `allay_disabled` | `false` | When `true`, the plugin applies `java-library` only and skips every other configurator (no required-property validation, no task registration, no dependency wiring). Use this to keep a subproject in `settings.gradle.kts` without breaking the build when its loader hasn't been updated to match the parent project's `minecraft_version`. The disabled subproject still appears in the IDE and can be edited; it just doesn't participate in builds until re-enabled. |
| `loader_neutral` | `false` | When `true` (TR-003), this subproject publishes a single loader-neutral JAR rather than a per-loader axis JAR — see §4.5 (`loaderNeutralLibraryMode()`). Allay's `apply()` takes a separate code path that runs only the loader-agnostic configurators (CorePlugins, GameArtifact, Annotations, Publishing, StandardTasks); per-loader configurators (manifest emission, mixin pipeline, runConfig, patched game JAR, mod-hosting publish) are skipped. `loader` / `loader_version` are not required (and have no effect) when this is `true`. |
| `java_version` | `25` | Sets the `--release` target for all `JavaCompile` tasks. |
| `fabric_version` | *(unset)* | When set AND `loader=fabric`, fabric-api (Fabric API) is added as an `implementation` dependency. Ignored for `loader=neoforge|forge` (those loaders bundle their API surface into the loader artifact itself). Also accepts the literal `latest` (AL-010 — see §3.3). |
| `mod_menu_version` | *(unset)* | When set AND `loader=fabric`, ModMenu is added as a dependency. Ignored for `loader=neoforge|forge`. Also accepts the literal `latest` (AL-010 — see §3.3). |
| `mod_menu_compile_only` | `false` | When `true`, ModMenu is added as `compileOnly` instead of `implementation`. Only consulted when ModMenu itself is added (see above). |
| `init_loader_testing` | `false` | When `true`, the loader's JUnit harness is added as a test dependency, the `test` task is configured for JUnit Platform, and the test working dir is set to `run/`. Loader-specific harness: `net.fabricmc:fabric-loader-junit` for `loader=fabric`, `net.neoforged:testframework` for `loader=neoforge`, `net.minecraftforge:testframework` for `loader=forge`. |
| _(library bundling — properties, none)_ | Library bundling has no property surface — see §4.1 for the consumer-driven `libBundle` configuration shape. |
| `jetbrains_annotations` | (built-in default) | Override for the JetBrains annotations version on `compileOnly`/`testCompileOnly`. |
| `allay_plugin_maven_local` | `true` | When `true`, Maven Local is added to the repository chain for the plugin's own group, so locally-published plugin builds are used without a SNAPSHOT promotion. |
| `allay_plugin_snapshot` | `false` | When `true` *and* `allay_plugin_maven_local` is `false`, the plugin's API jar is resolved at the SNAPSHOT version. |
| `selfHostedMavenUser` / `selfHostedMavenPass` | *(unset)* | When **both** are set, the `maven-publish` plugin is applied, the `maven` publication is registered, and `publishLocal` becomes available. The remote-repo registration is gated separately on `selfHostedMavenUrl` (see below). |
| `selfHostedMavenName` | `"SelfHostedMaven"` | Display name for the optional self-hosted remote Maven (drives the generated `publish*PublicationTo{name}Repository` task name). Default is generic; override with your org / project's name. |
| `selfHostedMavenUrl` | *(unset)* | When set, registers a self-hosted Maven on both the resolution side (`CompilationConfigurator`) and the publishing side (`PublishingConfigurator`, alongside the user/pass creds). When unset, **no** self-hosted Maven is added — the plugin no longer ships with a single-tenant default URL. Set this in `~/.gradle/gradle.properties` if you want every project to opt into the same repo. |
| `modrinth_token` | *(unset)* | Modrinth Personal Access Token. Required for any Modrinth workflow (§5.14). Recommended location: `~/.gradle/gradle.properties`. |
| `curseforge_token` | *(unset)* | CurseForge API token. Required for any CurseForge workflow (§5.14). Recommended location: `~/.gradle/gradle.properties`. |

The plugin must validate that required properties are present and fail with a clear
message if any are missing. Optional properties whose values are absent simply suppress
the related feature; their related tasks (e.g. `publishToModrinth`) will fail with an
explicit "missing credential" message if invoked anyway.

### 3.3. `latest` sentinel — curated version defaults (AL-010 half 1)

Three version properties — `loader_version`, `fabric_version`, and
`mod_menu_version` — accept the literal value `latest` (case-insensitive,
whitespace-trimmed) in addition to a real version string. When set to
`latest`, the plugin looks the value up in a hand-curated table keyed by
`minecraft_version` (see `me.roundaround.allay.versions.VersionDefaults`).
Any other value is passed through verbatim — `latest` is the only
sentinel; partial matches (`latest-snapshot`, etc.) do not trigger
resolution.

```properties
# gradle.properties — opt into curated defaults
minecraft_version=26.1
loader=fabric
loader_version=latest
fabric_version=latest
mod_menu_version=latest
```

Resolution semantics:

- **`loader_version=latest`** picks the value matching the current `loader`
  out of the row's per-loader struct. `loader=fabric` reads the `fabric`
  field, `loader=neoforge` the `neoforge` field, etc.
- **`fabric_version=latest`** reads the row's curated Fabric API version
  (the publisher's `+mc-version`-suffixed coord, e.g. `0.148.0+26.1.2`).
- **`mod_menu_version=latest`** reads the row's curated ModMenu version.
- **Unknown `minecraft_version`** → resolver throws a
  `GradleException` listing the table's known versions so the consumer
  can either pin to a known MC version or set the property explicitly.
- **Unvalidated loader at a known MC version** (table has the MC row
  but the loader column is null) → resolver throws with "set
  `loader_version` explicitly" pointing the consumer at the fallback.

Resolution timing is task-execution-time: the raw `Provider<String>`
fields on `AllayProperties` (`loaderVersion`, `fabricVersion`,
`modMenuVersion`) carry the verbatim property — including the literal
string `latest` — so `validateRequired()`'s `isPresent()` check and the
configurators' "is the addon opted in" guards keep working without
forcing the curated-table lookup. Sibling resolver accessors
(`resolvedLoaderVersion()` etc.) apply the sentinel substitution and
are what callers consume when they need the actual version string
(launcher coords, test framework coords, Fabric API coord, manifest
patcher inputs, task inputs for `Constants`/`PopulateModResources`).

Maintaining the table has two paths:

1. **Static table (in source)**: append a row to
   `VersionDefaults#buildTable`. Bumping the plugin version is required
   to ship the change; this is the right shape for "we've validated
   these versions for everyone."
2. **Per-user cache (on disk, AL-010 half 2)**: a maintainer runs
   `./gradlew :allayResolveVersions` to fetch the latest stable
   versions from the canonical mavens (FabricMC meta API,
   `maven.fabricmc.net`, `maven.terraformersmc.com`,
   `maven.neoforged.net`, `maven.minecraftforge.net`) and write them
   to `{gradleUserHome}/caches/allay/versions/{minecraftVersion}.json`.
   The resolver merges this cache file OVER the static table on a
   per-field basis — a non-null cache value wins, a null cache value
   falls through to the static table, and the cache can even introduce
   new MC versions the static table doesn't yet know about.
   `:allayResolveVersions` accepts a `--mc <version>` CLI flag for
   pre-populating a future MC release without touching project
   properties.

The two paths coexist; the cache file is the local override layer
maintainers reach for when refreshing defaults between plugin
releases.

### `:allayResolveVersions` task (AL-010 half 2)

Maintainer-invoked Gradle task that drives the cache half. Registered
under the `allay` group; reachable on every Allay-applied project
(including `allay_disabled=true` and umbrella mode — both keep the
configurator chain otherwise quiet but leave the version-cache task
wired).

- **Sources & filter logic**
  | Source | Endpoint | Filter / pick |
  |---|---|---|
  | Fabric loader | `meta.fabricmc.net/v2/versions/loader` | First entry with `stable=true` (loader is MC-independent). |
  | Fabric API | `maven.fabricmc.net/.../fabric-api/maven-metadata.xml` | Versions matching `*+{mc}` or `*+{mc}.*`; highest by leading-numeric semver. |
  | ModMenu | `maven.terraformersmc.com/releases/.../modmenu/maven-metadata.xml` | Highest version. (ModMenu's version doesn't encode the MC era directly — the maintainer reviews the cache file if the pick tracks a different era.) |
  | NeoForge | `maven.neoforged.net/releases/.../neoforge/maven-metadata.xml` | Versions starting with `{mc}.`; highest. |
  | Forge | `maven.minecraftforge.net/.../forge/maven-metadata.xml` | Versions starting with `{mc}-`; highest. Returns only the post-`-` component (LoaderProfile.FORGE re-prefixes the MC version when building coords). |

- **Per-source failure handling**: HTTP error, parse error, or
  no-matching-version logs a warning and writes `null` for that field.
  The cache then has explicit JSON nulls; the per-field merge with the
  static table picks up the static value if any. One flaky source
  doesn't take the whole task down.

- **CC compatibility**: the task fetches over the network at every
  run, so it's intentionally NOT configuration-cache friendly. Invoke
  with `--no-configuration-cache` if your project enables CC in
  `gradle.properties`. The cache file READ on the resolver side is a
  plain filesystem read — CC won't fingerprint changes to it, so a
  refreshed cache requires `--no-configuration-cache` (or
  `--rerun-tasks`) on the FIRST build after refresh for the new
  values to take effect. The trade-off is intentional — threading the
  cache read through a `ValueSource` would tangle the resolver-method
  signature with Gradle types for a per-user-home file that changes
  rarely.

---

## 4. DSL: `allay { }` Extension

```kotlin
// Library bundling has no DSL or property surface. The `libBundle`
// configuration is always created; consumers declare per-library deps
// directly with the standard Gradle dependency syntax. See §4.1 and
// the `dependencies { … }` block further down in this example.

allay {
  libraryMode()                          // see §4.5 — per-loader library subproject
  loaderNeutralLibraryMode()             // see §4.5 — loader-neutral library subproject (TR-003;
                                         //   also requires `loader_neutral=true` in gradle.properties)

  constants {
    setEnabled(false)                    // disable entirely
    put("KEY", value)                    // primitive or String
    putAll(map)
    clear()
  }

  annotations {
    enabled = false                      // disables all sub-features
    entrypoints { enabled = false }
    mixins { enabled = false }
    injectedInterfaces { enabled = false }
  }

  datagen {
    enabled = false                      // disables the runData task (default true)
    outputDir = "src/main/generated"     // committed generated-output dir (the default)
  }

  modrinth {
    projectId = "abc123"                 // slug or numeric ID
    dependencies {
      required("P7dR8mSH")               // fabric-api
      optional("mOgUt4GM")               // modmenu
    }
  }

  curseforge {
    projectId = 306612
    dependencies {
      required(306612)
    }
  }

  release {
    descriptionFile = file("README.md")  // or a dedicated MOD_DESCRIPTION.md
    changelogFile = file("CHANGELOG.md") // optional
    versionType = "release"              // "release" | "beta" | "alpha"
    gameVersions.set(listOf("26.1"))     // optional override; defaults to [minecraftVersion]
    loaders.set(listOf("fabric"))        // optional override; defaults based on plugin's loader
    sourcesJar = false                   // upload sources jar alongside binary (default false)
  }
}

dependencies {
  // `libBundle` is always created. Pin module versions with a BOM
  // platform dep, then declare per-module deps directly. Multi-library
  // bundling: arbitrarily many `libBundle("…")` declarations from any
  // libraries can coexist — each gets its own relocation namespace
  // derived from (group, artifactId) at JAR-assembly time.
  "libBundle"(platform("me.roundaround:trove-bom:1.0.0+26.1"))
  "libBundle"("me.roundaround:trove-fabric-config-gui")
  "libBundle"("me.roundaround:trove-fabric-network")
}
```

### 4.0. Umbrella project inheritance (AL-001 DSL hoist)

For multi-loader consumer mods, the umbrella project's `build.gradle.kts` can declare a single `allay { … }` block whose values flow into every loader subproject's extension via `Property.convention(parentProvider)`. Each loader subproject's plugin-apply walks `project.getParent()`, looks up the parent's `AllayExtension`, and invokes `child.inheritFrom(parent)` — wiring each managed `Property` to default to the parent's value. The umbrella becomes the single source of truth for keys that are identical across loaders; per-loader build files only carry genuine overrides.

```kotlin
// examplemod/gradle.properties  (the umbrella's root file)
//   group_id=com.example
//   mod_id=examplemod
//   mod_version=0.1.0
//   minecraft_version=26.1
//
// Library bundling has no property surface — each loader subproject
// declares its own `libBundle` deps in its build.gradle.kts. See §4.1.

// examplemod/build.gradle.kts  (the umbrella)
plugins {
  id("me.roundaround.allay")
}

allay {
  modrinth {
    projectId = "examplemod"     // inherited
  }
  release {
    versionType = "beta"         // inherited
    descriptionFile = file("README.md")
    sourcesJar = true
  }
}

// examplemod/fabric/build.gradle.kts  (a loader subproject)
plugins {
  id("me.roundaround.allay")
}

allay {
  modrinth {
    // projectId inherits "examplemod". Only the per-loader dependency
    // set is declared here — Fabric needs fabric-api, NeoForge doesn't.
    dependencies {
      required("fabric-api")
      optional("modmenu")
    }
  }
}
```

**Umbrella-mode detection.** A project applies Allay in *umbrella mode* when (a) `loader_version` is unset AND (b) it has at least one Gradle subproject. In umbrella mode the plugin registers the `allay { … }` extension and the `bootstrapLoaderSubprojects` task, then short-circuits — it skips the compile/run/publish configurator chain and skips required-property validation (the umbrella legitimately has no loader, so `loader_version` is absent by design). Both halves of the detection are load-bearing: "no `loader_version`" alone would mismatch a single-project consumer with an empty `gradle.properties`; "has subprojects" alone would falsely trigger on a multi-project layout where the root is also a publishable loader build. Both halves together pin the umbrella shape.

**What inherits, what doesn't.** Only managed-type fields (`Property<T>`, `ListProperty<T>`, `SetProperty<T>`, `RegularFileProperty`) participate. The current set:

| Sub-extension | Managed Properties (inherit) |
|---|---|
| top-level `allay` | `description`, `authors`, `repository` |
| `annotations` | `enabled`, `entrypoints.enabled`, `mixins.enabled`, `injectedInterfaces.enabled` |
| `modrinth` | `projectId`, `dependencies.{required, optional, incompatible, embedded}` |
| `curseforge` | `projectId`, `dependencies.{required, optional, incompatible, embedded}` |
| `release` | `descriptionFile`, `changelogFile`, `versionType`, `gameVersions`, `loaders`, `sourcesJar` |

Library bundling is no longer a row in this table — AL-002 retired the `library { … }` DSL block in favor of the `library_id` / `library_version` / `library_per_loader` project properties (SPEC §3.2). Property inheritance is handled at a different layer: `AllayProperties` reads the subproject's own `gradle.properties` first and falls back to the root file via `providers.gradleProperty(...)`, so values set once in the umbrella's `gradle.properties` are visible to every loader subproject automatically. No DSL-level convention wiring needed; no per-subproject re-declaration either.

The top-level `description`/`authors`/`repository` row (AL-001 follow-on): three identity-level mod-metadata properties on `AllayExtension` itself, written into the per-loader manifest by the patcher (`description` → `fabric.mod.json` `description` / `[[mods]].description`; `authors` → `fabric.mod.json` `authors` array vs. `[[mods]].authors` comma-joined string; `repository` → `contact.sources` on Fabric / `[[mods]].sourceURL` on NeoForge / Forge). The shape difference for `authors` is deliberate: the loaders' schemas store the field differently, and Allay's `ListProperty<String>` is the cross-loader source of truth; the FabricManifestPatcher emits a JSON array and the TomlManifestPatcher joins with `", "`. An authored manifest field always wins over the DSL value (matches the "consumer's choices win" tie-breaking the patcher uses for every other field) — useful for Fabric's richer `[{name, contact}]` object form that the flat `ListProperty<String>` can't express.

The `modrinth.dependencies` / `curseforge.dependencies` rows inherit *additively* (AL-036 follow-on): a subproject's `required("modmenu")` appends to the umbrella's `required("fabric-api")` to resolve as `[fabric-api, modmenu]`, rather than replacing it. Implementation note in `PlatformDependencies#inheritFrom`: the convention path is avoided because Gradle's `SetProperty.add(...)` discards a previously-set convention; `addAll(parent.getRequired())` captures the parent's set as an additive entry in the collector chain, which Gradle merges with any subsequent `add(...)` calls in declaration order. A consumer who wants to *fully replace* the inherited set (not augment it) can call `.set(...)` explicitly on the SetProperty — Gradle's standard "explicit set wins" semantics apply.

The following do NOT inherit and must still be re-declared on each loader subproject that needs them:

- `constants { put(…) }` — `ConstantsExtension` uses a plain `LinkedHashMap` for the user values. **AL-035 changed the surrounding plumbing rather than promoting the Map itself**: under an umbrella, the umbrella's `generateConstants` task emits a *shared* `Constants.java` into a common source dir that every loader subproject's main source set picks up via `srcDir(umbrellaGenerate)` (the same shape consumers use for hand-written shared code). The map is still per-extension; the inheritance is at the source-set / generated-file layer, not at the DSL level. Per-loader subprojects can still declare their own `constants { … }` block for loader-specific values; the umbrella's and each loader's outputs go to **different files**. The `className` Property on `ConstantsExtension` controls the generated class's simple name (managed Property — explicit `.set(…)` overrides take effect, but the default is *not* inherited from the umbrella because the per-loader and umbrella defaults intentionally differ — see §4.2). Naming clashes — umbrella and loader resolving to the same class FQN — fail at code-gen time with an explicit message; the defaults never collide, only explicit overrides can.
- `libraryMode()` — intentionally per-project (this project IS the library), not a shared knob.

The `library { … }` DSL block was retired by AL-002 — `library_id`, `library_version`, and `library_per_loader` are project properties now (§3.2). The retired block carried only `version` and `perLoader`, which were always natural fits alongside the already-property-driven `library_id` (which had to be a property to exist before the build script's `dependencies { … }` block evaluates). With the DSL block gone, the bundle configuration is also a fixed literal `libBundle` (was `{libId}Bundle`); see §4.1.

**Override semantics.** A loader subproject's local `someProperty.set(…)` always beats the inherited convention — standard Gradle `Property` semantics. The umbrella's value is a *default*, not a binding override.

**Lazy evaluation.** Convention inheritance captures the parent's `Provider`, not the eagerly-resolved value. If the umbrella's `allay { … }` block evaluates *after* a subproject's plugin applies (e.g. through `subprojects { … }`-driven ordering), the convention still resolves correctly because Gradle queries the `Provider` lazily at access time.

### 4.1. Library bundling — consumer-driven `libBundle`

Library bundling has no DSL or property surface. The plugin always creates
a `libBundle` Gradle configuration at apply time; activation is implicit
in whether the consumer declared any deps on it. The same configuration
acts as the consumer's `implementation` channel, the Shadow input, and the
extras-fold trigger — one dependency declaration covers all three.

```kotlin
// build.gradle.kts (consumer)
repositories {
    exclusiveContent {
        forRepository { mavenLocal() }
        filter { includeModuleByRegex("me\\.roundaround", "trove(-.+)?") }
    }
}

dependencies {
    // BOM platform pin: every artifact in trove-bom:V+MC's
    // <dependencyManagement> resolves at the matching version, so the
    // module deps below stay version-less.
    "libBundle"(platform("me.roundaround:trove-bom:1.0.0+26.1"))

    // Per-module deps — any number, from any libraries. Each one is
    // identified at resolution time by its (group, artifactId) and gets
    // its own Shadow relocation + asset-path rewrite + per-library
    // extras-fold.
    "libBundle"("me.roundaround:trove-fabric-config-gui")
    "libBundle"("me.roundaround:trove-fabric-network")
}
```

Multi-library + zero-config: a consumer can put deps for arbitrarily many
libraries on `libBundle` — from different groups, with different identities
— and each one gets its own relocation namespace. The plugin derives
per-library identity at Shadow-task execution time from each resolved
artifact's `(group, artifactId)`, collapsing multi-segment artifact ids
to their first dash-delimited segment (so `trove-fabric-core` and
`trove-fabric-gui` both belong to the `me.roundaround:trove` identity and
share one `BundleInfo` namespace).

Inter-module dependencies aren't spelled out by the consumer — they flow
from the published POMs the library itself ships. `libBundle` is created
with `transitive = true` so the closure resolves naturally; the library is
responsible for keeping the wrong things off the POM (loader / game /
shared-mixin deps via `compileOnly(...)`, inter-module deps via `api(...)`).

Loader-axis selection (e.g. picking `trove-fabric-core` on the Fabric
loader subproject vs. `trove-neoforge-core` on NeoForge): consumers spell
out the loader-suffixed coord directly per loader subproject. Each
loader subproject's `build.gradle.kts` carries its own
`dependencies { … }` block, so per-loader coord differences are the
natural place for the loader axis.

Auto-detection of "extras": the populate-time extractors (lang merge,
mixin config extract + rewrite, class tweaker merge) and the annotation
scanner's library JAR walk all key off path-based presence checks (e.g.
`assets/{libNamespace}/lang/` directory exists, the loader's manifest
exists in the JAR, the `{libNamespace}.classtweaker` entry exists). A
bundled plain-Java library that ships none of those contributes nothing
at those paths; the extractors are no-ops and the operation reduces to
Shadow's relocate + path rewrite. The "full fold" path (Trove today,
RoundaLib historically) just happens to add the lang / mixin /
class-tweaker / interface-injection files on top.

Repository selection for any library is the consumer's responsibility —
same as any other Gradle dependency. The plugin does not pin repositories
for libraries.

Per-library derived values:

| Derived value | Rule |
|---|---|
| `libGroup` | The `(group, artifactId)`'s `group` |
| `libId` | First dash-delimited segment of the artifact's id ({@code trove-fabric-core} → {@code trove}) |
| `libPackagePrefix` | `{libGroup}.{libId}` (e.g. `me.roundaround.trove`) |
| Bundle configuration name | Literal `libBundle` |
| `bundleInfoClass` | `{libPackagePrefix}.gen.BundleInfo` — one per bundled library |
| `assetNamespace` | `{libId}` → produces `assets/{libId}/` paths |

### 4.2. `constants`

Controls the generated constants class.

- Always-included keys when constants generation is active:
  `GROUP_ID`, `MOD_ID`, `VERSION`, `MINECRAFT_VERSION`, `FULL_VERSION`,
  `GRADLE_PLUGIN_VERSION`, plus — only on a *per-loader* project —
  `LOADER` and `LOADER_VERSION`. The two loader fields come from the
  consumer's `loader` / `loader_version` properties (§3) and let
  common-source-set code branch on the active loader at runtime without
  depending on Allay's internal `LoaderProfile` enum. The **umbrella's**
  `Constants` omits both loader fields because the umbrella is loader-
  agnostic by construction (no `loader_version` property — the
  umbrella-mode detection at §4.0 requires it absent).
- Adding any user-defined value implicitly enables generation. `setEnabled(false)`
  forcibly disables it.
- Supported types: `String`, `int`, `long`, `float`, `double`, `boolean`, `byte`,
  `short`, `char`. Anything else throws.

**Generated class location and naming (AL-035).** The generated FQN is
`{groupId}.{modId-with-dashes-as-dots}.generated.{className}`. The
simple `{className}` is a managed `Property<String>` on
`ConstantsExtension` whose default convention varies by project shape:

| Project shape | Default `className` | Output dir |
|---|---|---|
| Single-project consumer (no umbrella parent) | `"Constants"` | `{buildDir}/generated/sources/java/constants/` |
| Umbrella (no `loader_version` + has subprojects) | `"Constants"` | `{umbrellaBuildDir}/generated/sources/java/constants-common/` |
| Per-loader subproject under an Allay umbrella | `"{LoaderPascalCase}Constants"` (`FabricConstants`, `NeoForgeConstants`, `ForgeConstants`) | `{subprojectBuildDir}/generated/sources/java/constants/` |

The PascalCase mapping is owned by `LoaderProfile.pascalCaseName()` so the
human capitalization stays canonical — in particular NeoForge's mid-string
F. Defaults are set by `ConstantsConfigurator` at apply time (not on
`ConstantsExtension` itself) so the right default flows from project
context. A consumer can override either side with `className.set("…")`.

**Cross-project flow.** When `ConstantsConfigurator` runs on a per-loader
subproject and detects an Allay-umbrella parent (parent has an
`AllayExtension` AND no `loader_version` AND has subprojects), it adds
the umbrella's `generateConstants` output dir as an extra `srcDir` on the
loader's main source set. Compilation pulls in both the umbrella's
`Constants.java` and the loader's `{Loader}Constants.java` automatically
— the same shape consumers use today for hand-written shared code in a
`common/` directory.

**Naming-clash guard.** `generateConstants` on the loader subproject
captures the umbrella's effective `className` via a lazy Provider and,
at task-execution time (*not* configuration time, so this stays
configuration-cache-friendly), compares against its own. If the two
resolve to the same simple name (so the package-by-construction-identical
FQNs collide), the task fails with a message naming both project paths
and pointing at `allay { constants { className.set("…") } }` for the
fix. Under defaults the names never collide; only an explicit
`className.set(…)` on both can produce the error.

### 4.3. (Removed — `variants`)

The `variants { create(...) }` block was retired in favor of multi-subproject
layouts. Section number preserved so cross-references in earlier published
copies still resolve. See §5.10 for the retired runtime contract.

### 4.4. `annotations`

Toggles the annotation-driven auto-registration features (entrypoints, mixin discovery,
injected interfaces). All are enabled by default. Disabling the parent `annotations`
extension disables all three children. Disabling all three children also disables the
parent.

### 4.4.1. `datagen`

Configures the loader-neutral data-generation feature (§5.21). Two managed
properties, both inherited by per-loader subprojects under an umbrella via the
AL-001 DSL hoist (`inheritFrom`):

| Property | Type | Default | Effect |
|---|---|---|---|
| `enabled` | `Boolean` | `true` | When `false`, the `runData` task stays registered but is disabled (`setEnabled(false)` in `afterEvaluate`). |
| `outputDir` | `String` | `"src/main/generated"` | Generated-output directory, resolved against the project directory. Added as a `main` resources `srcDir` so committed generated assets are packaged; passed to the launcher as `--output`. |

### 4.5. `libraryMode()` and `loaderNeutralLibraryMode()`

Two library-mode flavors. Both mark the project as the *library itself* and
disable the consumer-mode pipelines that wouldn't make sense for a library
(`populateModResources`, `Constants` generation, the relocating shadow JAR).
They differ in whether the library has a loader axis.

**`libraryMode()`** — per-loader library subproject. The project
declares `loader=fabric|neoforge|forge` + `loader_version=…` in its
`gradle.properties`; Allay runs the full configurator chain for that loader.
The published JAR's coord is `{group}:{libId}-{loader}-{name}` and carries a
hand-authored loader manifest at `src/main/resources/`. Used by Trove's
per-loader modules (`core`).

**`loaderNeutralLibraryMode()`** (TR-003 + TR-017) —
loader-neutral library subproject. The project declares `loader_neutral=true`
in its `gradle.properties` (and omits `loader` / `loader_version` — they're
meaningless without an axis to pin). Allay takes a separate code path in
`AllayPlugin.apply()` that runs only the loader-agnostic configurator subset:
`CorePluginsConfigurator` (java-library + maven-publish),
`CompilationConfigurator` (Java release config + JetBrains annotations +
plugin API on compileOnly + the loader-agnostic Maven repos; loader-axis
bits gated on a non-null activeLoader skip themselves), the curated
sponge-mixin coord on compileOnly (`Constants.LOADER_NEUTRAL_MIXIN_COORDINATE`,
pinned to whatever the curated Fabric loader bundles) + the FabricMC Maven
that hosts it, `GameArtifactConfigurator` (Mojang JAR onto compileOnly —
the configurator is explicitly loader-agnostic), `AnnotationsConfigurator`,
`PatchGameJarConfigurator` (loader-agnostic — for loader-neutral libraries
without `@InjectedInterface` sources the patch step is a no-op byte-copy),
`PublishingConfigurator`, and `StandardTasksConfigurator`. Every per-loader
pipeline is skipped (no manifest emission, no per-loader mixin extractor
input, no `runClient`/`runServer`, no interface-injection writer, no
mod-hosting publish). The published JAR's coord is `{group}:{libId}-{name}`
(no loader segment) and carries no loader manifest — by design, this JAR
can't be loaded standalone as a Fabric / NeoForge / Forge mod, only bundled
into a consumer mod via the library-bundling pipeline. The bundle pipeline
discovers loader-neutral library mixins via the TR-017 manifest-free path
in `LibraryMixinExtractor` (glob `*.mixins.json` at JAR root when the
loader manifest is absent), and reads interface-injection metadata via
AL-018's `@InjectedInterface` bytecode scanner — no per-loader sidecars
required in the loader-neutral JAR. Used by Trove's loader-neutral modules
(`common`, `observables`, `network`, `config`, `gui`, `config-gui`).

The DSL method itself is documentation: the mode-switch in `apply()` reads
the `loader_neutral` property, not the DSL flag (DSL execution happens
after `apply()` returns, so apply() can't read DSL state). Setting both
the property and the DSL method is the recommended shape — the property
makes the build wire correctly and the DSL method makes the intent
visible to anyone reading the build script.

### 4.6. `modrinth`

Declares the consumer mod's Modrinth project identity and dependency relations. When
`projectId` is set, the Modrinth workflows (§5.14) are eligible for that project.

- `projectId` — the project's Modrinth slug or numeric ID. Required to enable any
  Modrinth workflow for this project.
- `dependencies { … }` — declarative sub-block:
  - `required(idOrSlug)` — declares a hard dependency.
  - `optional(idOrSlug)` — declares an optional dependency.
  - `incompatible(idOrSlug)` — declares a known incompatibility.
  - `embedded(idOrSlug)` — declares that this mod ships another project's content
    embedded inside it.

Dependency declarations are static and shared across every uploaded version. The
plugin sends them with each upload and replaces them on description-refresh runs.

### 4.7. `curseforge`

Declares the consumer mod's CurseForge project identity and dependency relations.
Same shape as `modrinth { }`, but project IDs and dependency identifiers are CurseForge
numeric project IDs (not slugs).

### 4.8. `release`

Per-version metadata shared across all platform workflows. None of these are required;
sensible defaults are derived from the build context.

- `descriptionFile` — the markdown file used as the project page body for description
  refreshes (§5.14, workflow 3). Default: `README.md` at the project root if it exists;
  otherwise unset (description refreshes will skip).
- `changelogFile` — markdown file whose contents become the version's changelog at
  upload time. Default: `CHANGELOG.md` at the project root if it exists; otherwise
  empty.
- `versionType` — one of `"release"`, `"beta"`, `"alpha"`. Default inferred from the
  mod version: a version containing `-alpha` → `alpha`, containing `-beta` → `beta`,
  otherwise `release`.
- `gameVersions` — list of game versions the published artifact is compatible with.
  Default: `[minecraftVersion]` (the single targeted game version). May be widened
  retroactively via the compatibility-update workflow (§5.14, workflow 2).
- `loaders` — list of loader identifiers (e.g. `"fabric"`, `"forge"`, `"neoforge"`).
  Default: a singleton list of the loader the plugin targets.
- `sourcesJar` — when `true`, the sources JAR is uploaded as an additional file
  alongside the binary. Default `false`.

---

## 5. Behavioral Specification

### 5.1. Compilation

- Project group is set to `group_id`; project version is set to `{mod_version}+{minecraft_version}`.
- The base archive name is set to `mod_id`. The full filename therefore follows the form
  `{mod_id}-{mod_version}+{minecraft_version}[-sources].jar`.
- All `JavaCompile` tasks are configured with:
  - encoding `UTF-8`
  - `--release` set to `java_version`
- A sources jar is enabled (`withSourcesJar()`).
- The plugin's own API jar (classifier `api`) is added to `compileOnly` and
  `testCompileOnly` so consumer code can reference the auto-registration annotations.

### 5.2. Repositories

The following repositories are added in `afterEvaluate`:

- The configured self-hosted Maven (only when `selfHostedMavenUrl` is set — §3.2). The repository name is `selfHostedMavenName` (default `"SelfHostedMaven"`). When the property is unset, no self-hosted repo is registered; the plugin no longer ships with a single-tenant default URL.
- The active loader's official Maven (always; URL determined by `loader`):
  - `loader=fabric` → FabricMC Maven (`https://maven.fabricmc.net/`).
  - `loader=neoforge` → NeoForged Maven (`https://maven.neoforged.net/releases/`).
  - `loader=forge` → MinecraftForge Maven (`https://maven.minecraftforge.net/`).
- The ModMenu repository (only when `mod_menu_version` is set AND `loader=fabric`).
- **Maven Central** (always, unfiltered). Required to resolve the JetBrains
  annotations Allay adds to `compileOnly`/`testCompileOnly`, AND the Central
  transitives that Fabric's installer-listed libraries pull in
  (e.g. `sponge-mixin` requires `com.google.guava` and `com.google.code.gson`).
  Originally registered with an `exclusiveContent` filter restricted to
  `org.jetbrains`, but that broke transitive resolution as soon as loader
  libraries landed on classpath; whitelisting every group Mojang + Fabric +
  ASM transitively need would be a maintenance burden. A consumer who wants
  tighter reproducibility can layer their own exclusive filter on top.
- Maven Local (conditionally, with an exclusive content filter limited to
  the plugin itself, when `allay_plugin_maven_local == true`). The retired
  `library.local = true` flag used to add the shared library's modules to
  this carve-out; that registration moved to the consumer's
  `repositories { … }` block (see §4.1's documented `exclusiveContent {
  forRepository(::mavenLocal) filter { includeModuleByRegex(libGroup,
  "{libId}-.*") } }` pattern).

The exclusive content filter on Maven Local is required: an unrestricted Maven Local
would bypass reproducibility for every dependency. (Maven Central doesn't get the
same treatment because its inclusion is necessary for loader-library transitives —
the controlled-mirrors stance bends here, but only for Central where the universe
of artifacts is well-known and audited.)

### 5.3. Dependencies

Always added:

- `org.jetbrains:annotations` on `compileOnly` and `testCompileOnly`.
- Allay's own API jar on `compileOnly` and `testCompileOnly`.
- The active loader's launcher artifact on `implementation`. Coordinates depend on
  `loader`:
  - `loader=fabric` → `net.fabricmc:fabric-loader:{loader_version}`.
  - `loader=neoforge` → `net.neoforged:neoforge:{loader_version}`.
  - `loader=forge` → `net.minecraftforge:forge:{loader_version}`.

Added via Allay's game-artifact resolver (§5.15):

- The game itself, on the `minecraft` configuration. Because Allay targets Minecraft
  26.1+, this artifact is the named/un-obfuscated game JAR fetched from Mojang's CDN;
  no accompanying mappings dependency is added. Allay produces this entry directly
  from the Mojang version manifest, not via an upstream toolchain plugin.
- The Mojang-declared library set (LWJGL, log4j, slf4j, brigadier, datafixerupper,
  joml, …) on the `minecraft` configuration as a `FileTree` over the cached
  libraries directory. The `minecraft` configuration extends `compileOnly` and
  `runtimeOnly`, so consumer compileClasspath sees these libraries automatically.
  Native JARs are downloaded the same way and exposed to `extractNatives` for the
  `runClient`/`runServer` JVM args; including them on the compile classpath is
  harmless (they contain no Java types the consumer would import).

Added when `loader=fabric`, via {@code FabricInstallerLibrariesValueSource}:

- The libraries declared inside the resolved Fabric loader JAR's
  `fabric-installer.json` resource (sponge-mixin, ASM 9.x, mixinextras,
  tiny-mappings-parser, access-widener, …) on `implementation`. Required because
  `fabric-loader-X.pom` is a stub with no `<dependencies>` element — Fabric ships
  its compile-time library list inside the loader JAR. Loom does the same read at
  configuration time.

Added when `loader=neoforge|forge`, via Gradle attribute-based variant selection:

- The launcher artifact's `modDevApiElements` variant (FML, the event bus,
  sponge-mixin, ASM, fancymodloader, …) on `implementation`. Without explicit
  `Category.LIBRARY` + `Usage.JAVA_API` attributes, Gradle's default matching
  picks the published `universalJar` variant which has only NeoForge/Forge's
  helper APIs (no FML, no bus). ModDevGradle solves this the same way; Allay
  does it directly so consumers don't need a separate plugin.

Added conditionally (loader-scoped — only consulted on the loaders that have an
analogous concept):

- Loader JUnit harness on `testImplementation` (when `init_loader_testing == true`).
  - `loader=fabric` → `net.fabricmc:fabric-loader-junit:{loader_version}`.
  - `loader=neoforge` → `net.neoforged:testframework:{loader_version}`.
  - `loader=forge` → `net.minecraftforge:testframework:{loader_version}`.
- Fabric API on `implementation` (when `fabric_version` is set; `loader=fabric`
  only). If the version contains `+`, it's used as-is; otherwise the game
  version is appended.
- ModMenu (when `mod_menu_version` is set; `loader=fabric` only; configuration
  depends on `mod_menu_compile_only`).

#### 5.3.1. Library-mode scope override

When `libraryMode()` is set (§4.5), every dep listed above as `implementation`
is rerouted onto `compileOnly` + `testCompileOnly` + `testRuntimeOnly` instead. With
`java-library` applied:

- `compileOnly` keeps the dep on `compileClasspath` (so the library compiles against
  the loader / userdev / Fabric API / etc.) but excludes it from the published POM
  — exactly the hygiene a shared library needs so a downstream consumer's
  `libBundle` resolution closure doesn't accidentally pull in the library's
  loader deps as transitives.
- `testCompileOnly` + `testRuntimeOnly` restore compile + runtime visibility for
  the library's own tests; test configurations don't propagate to the published
  POM either.

`runClient`/`runServer` on a library-mode project augments the JavaExec classpath
with `compileClasspath` so the same `compileOnly` deps are resolvable at task
execution. The launcher coord, the Fabric-installer-listed libraries, the
NeoForge/Forge userdev libraries, Fabric API, ModMenu (regardless of
`mod_menu_compile_only`), and QSL all flow through this override.

The loader JUnit harness stays on `testImplementation` in either mode — test scopes
never reach the published POM, so no override is needed there.

### 5.4. Library Bundling

The library is consumed as a published binary dependency — its compiled `.class` files,
resources, mixin configs, and lang files are pulled in directly from Maven, *not*
extracted into the consumer's source set. All transformations needed to give the consumer
mod a private, conflict-free copy of the library happen at JAR-assembly time.

The boundary between Allay's responsibilities and the library's is sharp:

- **The library** publishes its module graph in the standard Gradle way — inter-module
  deps via `api(...)` so they appear as compile-scope dependencies in each module's POM
  and Gradle resolves the closure transitively for any consumer; loader / game /
  shared-mixin deps via `compileOnly(...)` so they DO NOT appear in the published POM
  and don't bleed into the consumer's bundle resolution. Each release also publishes a
  `{libGroup}:{libId}-bom:{version}+{minecraftVersion}` artifact whose
  `<dependencyManagement>` pins every `(loader, module)` pair at the same version, so
  consumers don't need to repeat the version per dep.
- **Allay** always creates the literal `libBundle` Gradle configuration at
  plugin-apply so the consumer can declare deps directly on it. At
  Shadow-task execution time, Allay walks the resolved artifacts, derives one
  `LibraryIdentity` per `(group, libraryShortName)` pair, and applies the §5.4
  transformations per identity (multi-library aware).
- **The consumer** declares deps directly on `libBundle` with the standard
  `dependencies { "libBundle"(...) }` syntax — any number of libraries, any
  versions. Typical shape: a `platform(…-bom:V+MC)` dep to manage versions,
  then per-module deps. The consumer never restates the library's internal
  module graph — that lives in the published POMs.

The pipeline activates whenever `libBundle` has any declared dep:

1. **Configuration registration.** At plugin-apply time the plugin creates the
   literal `libBundle` Gradle configuration, `transitive = true`,
   `canBeConsumed = false`, `canBeResolved = true`. The sources-classifier
   sibling `libBundleSources` is registered alongside it for IDE source-attach
   but is **not** added to any source set.

   Where each library actually resolves from — Maven Central, the Roundaround
   Maven, `mavenLocal()`, a self-hosted internal mirror — is the consumer's
   call, made via the standard `repositories { … }` block. Allay does not pin
   a repository for any library.

   Per-module deps live in the standard `dependencies { "libBundle"(...) }`
   block. Transitive resolution closes over each library's own inter-module
   graph from the published POMs (the library's `api(...)` declarations);
   loader / game / shared-mixin deps stay out of that closure because the
   library declares them via `compileOnly(...)` and they're absent from the
   POM. The consumer's own copy of the game, the loader, and any higher-level
   dependencies still reaches the project through Allay's standard
   configurators.

2. **Build-time consumer info injection.** The plugin generates a contract class in a
   sub-package of the library's public namespace (`{libPackagePrefix}.gen.BundleInfo`)
   into the consumer's main source set. The class exposes the consumer's `MOD_ID`,
   `GROUP_ID`, `VERSION`, `MINECRAFT_VERSION`, and `FULL_VERSION` as
   `public static final String` fields. Library source code reads consumer mod identity
   through this class. Because both the library's references to the class and the class
   itself are in the library's namespace, Shadow's relocation rule rewrites them
   together into the consumer-private namespace. (See §5.7.)

3. **Annotation scanning.** `processAnnotations` walks the bundled library JARs alongside
   the project's compiled classes, picking up `@Mixin` classes, their target lists, any
   `@MixinEnv` overrides, and any other plugin annotations the library uses. (See §5.6.)

4. **Lang merging.** During `populateModResources`, lang files are read directly from
   each bundled library JAR (under `assets/{libId}/lang/`). `${modId}` placeholders are
   expanded against the consumer's mod ID, then merged with the consumer's project lang
   files. The merged output is written under `assets/{modId}/lang/`. The library's
   originals are *excluded* from the Shadow output to avoid duplicating these entries.

5. **Mixin manifest discovery.** During `populateModResources`, each bundled library
   JAR's mod manifest is parsed; its `mixins` array enumerates the mixin config files
   the library ships. For each one the plugin reads the JSON, rewrites the `package`
   field to the relocated namespace, renames the file with a `{modId}.` prefix, and
   writes it to the consumer's processed-resources output. The renamed file paths are
   then added to the consumer's own FMJ `mixins` array. The library's original mixin
   config files are *excluded* from the Shadow output.

6. **Shading.** See §5.9.

End-state guarantees:

- **Public-name compile, private-name ship.** Consumer source code references the
  library by its public package name (`{libPackagePrefix}.…`); the shipped JAR
  contains the library only at the relocated namespace
  (`{groupId}.{modId}.{libId}.…`).
- **Per-consumer privacy.** No two mods that bundle different versions of the library
  collide in a shared JVM — each consumer ships its own privately-namespaced copy.
- **Build-time host introspection.** Library code reads consumer mod identity from a
  generated, relocation-friendly contract class — without source-set wiring or
  string-template substitution at extraction time.
- **Loader invisibility.** The library is not a mod from the loader's perspective —
  there is no second mod manifest (FMJ for Fabric, `META-INF/neoforge.mods.toml` for
  NeoForge), and no second mod entry in the user's mod list. The library-FMJ
  exclusion check matches by manifest filename inside any JAR resolved on the
  bundle configuration, not by literal name.

A re-implementation must reproduce these properties.

### 5.5. Resource Population

The `populateModResources` task computes a single output directory that gets folded
into the standard `processResources` task with an INCLUDE duplicate strategy. It does
three things; the second is loader-specific.

1. **Lang file merging.** All discovered lang files (across the project's resources
   dirs *and* the bundled-library lang entries) are merged per-language. Entries are
   sorted by key, written as `assets/{modId}/lang/{lang}.json`, and Groovy-template
   placeholders (`${modId}`) are expanded against the build context. Loader-agnostic
   — every loader serves assets from the same `assets/{namespace}/lang/` layout.

2. **Mod manifest patching (loader-specific).** The source manifest is read,
   augmented, and rewritten to the output dir. The manifest filename, format, and
   key names depend on the active loader (per `LoaderProfile`):

   | Loader | Manifest path | Format | Library |
   |---|---|---|---|
   | Fabric | `fabric.mod.json` | JSON | Gson |
   | NeoForge | `META-INF/neoforge.mods.toml` | TOML | in-house `me.roundaround.allay.util.toml.TomlDocument` (AL-029) — order-preserving parser / writer scoped to the mod-manifest subset; no external runtime dep |
   | Forge | `META-INF/mods.toml` | TOML | same as NeoForge |

   Patches applied (logical contract; the per-loader writer maps each step to its
   format's idioms):

   - **Auto-detected entrypoints.** For Fabric: merged into the existing
     `entrypoints` map; types sorted in a deterministic order (`main, client, server,
     preLaunch, modmenu, then any unknown types alphabetically`). For NeoForge/Forge:
     no `entrypoints` block is emitted — those loaders discover the `@Mod`-annotated
     class at runtime via FML. The annotation scanner instead **validates** that the
     consumer ships exactly one `@Mod` class whose value matches `mod_id`; a
     missing / duplicate / mismatched `@Mod` fails the build with an actionable
     message rather than producing a silently-broken JAR.
   - **Auto-discovered mixin configs.** For Fabric: one mixin config filename
     per discovered package, added to the top-level `mixins` array (sorted). For
     NeoForge/Forge: each mixin config filename added to `[[mixins]] config`
     entries in the TOML.
   - **Resolved injected-interface entries.** Per-loader manifest key (the
     "interface-injection key"):
     - Fabric: `custom["loom:injected_interfaces"]` (slashes for class names).
     - NeoForge: `interfaceInjections = "META-INF/interface_injections.json"`
       key on the `[[mods]]` entry, with the sidecar JSON carrying the same
       target → interfaces map (slashes for class names) the Fabric inline form
       uses. Source-tree path: `TomlSourceManifestUpdater`; populate-time path:
       `TomlManifestPatcher`. Both write the sidecar at the same conventional
       relative path so source and built JAR layouts match.
     - Forge: same shape as NeoForge (same key, same sidecar layout).
   - **`Built with Allay v{version}.` footer** appended to the description (only if
     not already present), on its own line — separated from any preceding
     description text by a newline rather than a space. `{version}` is the release
     version: a trailing `-SNAPSHOT` suffix is dropped (a plugin build stamped
     `0.1.0-SNAPSHOT` yields `Built with Allay v0.1.0.`). The description field
     name varies per loader format
     (Fabric: `description`; NeoForge/Forge: `description` under `[[mods]]`).
     The description content is seeded from `allay.description` (AL-001 follow-on)
     when the consumer's authored manifest doesn't already carry a description;
     an authored description wins over the DSL value, and the footer appends to
     whichever source supplied it.
   - **Identity-level fields** (AL-001 follow-on, all three optional). Each is
     skipped when the authored manifest already carries the corresponding field:
     - `allay.authors` → Fabric `authors` array (`[{name, contact}]` rich form
       preserved when the consumer authored one of those instead); NeoForge / Forge
       `[[mods]].authors` comma-joined string.
     - `allay.repository` → Fabric `contact.sources`; NeoForge / Forge
       `[[mods]].sourceURL`. Distinct from a future `homepage` / `displayURL`
       knob (which would map to the user-facing project page).
   - **Game version dependency.** `depends.minecraft` (or per-loader equivalent
     dependency block) filled in if missing, using the configured game version with
     the patch component replaced by `*` (e.g. `1.21.2` → `1.21.*`).
   - **Loader-API dependency.** Fabric: `depends.fabric-api` filled in as `*` if
     `fabric_version` is set and the key is missing. NeoForge/Forge: implicit (the
     loader artifact provides the API).
   - **Top-level defaults.** Missing top-level keys filled in: `schemaVersion: 1` /
     loader-specific equivalent, `id: ${modId}`, `version: ${version}`, `icon:
     assets/${modId}/icon.png`, `environment: "*"` / per-loader equivalent.
     `${modId}` and `${version}` tokens expanded everywhere.

3. **Mixin config file generation.** Loader-agnostic — SpongePowered Mixin is
   used by all three loaders. For each unique package containing a discovered
   mixin class:
   - If the project already provides a mixin config file with the conventional
     name, it is read in.
   - Otherwise a stub is generated with `required: true`, `minVersion: "0.8"`,
     `package: {pkg}`, and an empty `injectors.defaultRequire: 1`.
   - Discovered mixins are bucketed by environment (`mixins`/`client`/`server`
     per auto-detection or override) and added under the appropriate keys, with
     class names sorted alphabetically. Environment keys are written in the order
     `mixins → client → server → other (alphabetical)`.

   Only the *reference* to the mixin config from the mod manifest differs by
   loader (see step 2 above); the mixin config file itself is universal.

4. **`pack.mcmeta` emission.** Loader-agnostic — every loader's resource-pack
   registration consults the same vanilla file, but only some tolerate its
   absence: Fabric synthesizes a default; NeoForge's
   `ResourcePackLoader.readWithOptionalMeta` returns default `Pack.Metadata`
   when the JSON section is missing; **Forge** calls vanilla
   `Pack.readPackMetadata`, which returns `null` when the file is missing —
   the per-mod pack is then dropped silently (only a "Missing metadata in
   pack mod:{modId}" WARN logged) and every blockstate / model / texture
   from the mod renders as the magenta/black missing texture in dev runs.
   To keep the produced JAR uniform across loaders, Allay emits a minimal
   `pack.mcmeta` at the JAR root unconditionally — skipped only when the
   consumer hand-authored one in any of their resource srcDirs (the
   source-merged `common/src/main/resources/` is checked alongside the
   loader subproject's own resources dir, so an authored file in either
   wins). Content:
   - `description` — `allay.description` if set, else the modId.
   - `pack_format` — the resource pack format for the configured MC
     version. Hardcoded to 84 (MC 26.1) per SPEC §1.1's MC 26.1+ scope;
     future MC versions add an entry to the lookup table inside
     `PackMetadataWriter`.

The conventional mixin config file name and the package-to-config mapping are loader-
specific. In the current implementation, the rule is: any package whose path contains
a segment named `mixin` (e.g. `…mixin`, `…mixin.client`) becomes its own config; the
file name is derived from the path by replacing dots with underscores, prefixed by the
mod ID, and suffixed with `.mixins.json`.

### 5.6. Annotation Processing

`processAnnotations` performs a post-compilation bytecode scan to drive auto-registration.
It does NOT use the JVM annotation processor API; it walks `.class` files directly with
ASM. The scan covers two corpora:

1. **Project classes.** The output of `compileJava`, scanned for:
   - **`@Entrypoint(value)`** on classes, methods, or fields — the type-level reference is
     stored as `fully.qualified.ClassName`; a method or field reference is stored as
     `fully.qualified.ClassName::memberName`.
   - **`@Mixin(targets)`** (the loader's own mixin annotation) — the set of target
     classes is recorded for each mixin class. (When the targets are specified by string
     instead of class literal, the string is taken verbatim. Inner classes are collapsed
     to their outer class name.)
   - **`@MixinEnv(env)`** (plugin annotation) — overrides the auto-detected environment
     for a mixin class.
   - **`@InjectedInterface`** (plugin annotation) — marks an interface as a candidate
     for interface injection; the target classes come from the mixin classes that
     implement it.
   - **`@DataGen`** (plugin annotation) — marks a data-generation provider class. The
     class FQN is recorded in `ScanResult#datagenProviders` (in scan order) and handed
     to the loader-neutral `runData` launcher (§5.21). It is deliberately **NOT** folded
     into entrypoints / mixins / the mod manifest — the manifest patchers ignore this
     field entirely. Data generation is a build-time concern; nothing about it reaches
     the shipped artifact.
2. **Game classes.** When mixin scanning is enabled, the game JAR resolved by Allay's
   game-artifact resolver (§5.15) is scanned, but only for the classes that any
   project mixin actually targets, to read the loader's `@Environment` annotation.
   This drives the environment-of-the-mixin auto-detection. Because Allay targets
   Minecraft 26.1+, this JAR is already in its final named form — there is no
   mappings-namespace selection step here, and the class names recorded by the
   project-class scan can be matched against the game JAR's class names directly.
3. **Bundled library classes.** When the library is active (AL-018), every JAR on the
   `libBundle` configuration is scanned in a separate scanner instance, and only
   the resolved `@InjectedInterface` map (interface FQN → target class FQNs, resolved
   through `@Mixin` classes within the same library JAR that implement the
   interface) is merged into the consumer's `ScanResult`. The library's own
   `@Mixin` / `@MixinEnv` / `@Entrypoint` / `@Mod` declarations are intentionally
   filtered out at the merge boundary — the library ships its mixins via its own
   extracted-and-rewritten mixin config (§5.4 step 5), and its entrypoints / FML
   classes are the library's own; folding them into the consumer's mixin map /
   entrypoint list / FML validation would either duplicate config emission or
   break the one-`@Mod`-per-jar invariant. The post-Shadow-relocation FQN
   tracking is handled at JAR-finalization time: `LibraryBundleConfigurator`'s
   `relocateJsonResources` `doLast` rewrites both dotted (mixin configs, TOML
   manifests) AND slashed (Fabric `loom:injected_interfaces`, NeoForge / Forge
   `META-INF/interface_injections.json` sidecar) forms of the library package
   prefix so the manifest's class references match the relocated bytecode.

Auto-detection rules for a mixin's environment:

- If `@MixinEnv` overrides exist on the mixin class, use that value.
- Otherwise, look up the loader's env-strip annotation on each target class:
  Fabric's `@net.fabricmc.api.Environment(EnvType.{CLIENT,SERVER})`, or
  NeoForge / Forge's `@OnlyIn(Dist.{CLIENT,DEDICATED_SERVER})` from
  `net.neoforged.api.distmarker` / `net.minecraftforge.api.distmarker`
  respectively. The scanner accepts all three descriptors; `EnvType.SERVER`
  and `Dist.DEDICATED_SERVER` normalize to the same canonical `"server"`.
  - All targets agree on the same environment → use it.
  - Targets disagree, or any target has no environment annotation → `mixins` (common).

> The raw Mojang JAR downloaded by `fetchGameJars` today carries none of
> these — Mojang ships pure source bytecode and the loader-side strippers
> apply their annotations later. Refinement against the raw JAR is therefore
> a no-op in practice, and every non-overridden mixin lands at common. The
> substrate exists so that swapping in a loader-annotated JAR source later
> (e.g. AL-015's interface-injection-patched JAR, or a future deobf path
> that runs the loader's stripping pass first) lights env detection up
> without touching `ProcessAnnotationsTask` or `ClassFileScanner`.

The scan output is serialized to a single text file (`build/allay/annotations/out.txt`),
which `populateModResources` later reads. This indirection keeps the heavy task properly
cacheable and lets the resource task avoid re-scanning.

**Stripping the build-time annotations from the shipped artifact.** Allay's own API
annotations — `@Entrypoint`, `@MixinEnv`, `@InjectedInterface`, `@DataGen` — are
`RetentionPolicy.CLASS` by necessity: the scanner reads them straight from compiled
bytecode, so `SOURCE` retention would make them invisible to it. The cost is that they survive into the consumer's compiled
classes, and the `me.roundaround.allay.api.*` types they reference are `compileOnly` and never
bundled. Left in the shipped JAR, a mixin class carrying `@MixinEnv` makes SpongePowered
Mixin's annotation scanner log `ClassNotFoundException: me.roundaround.allay.api.MixinEnv$Env`
at load time. Because every build-time consumer of these annotations (the scan, mixin-config
generation, interface-injection manifest emission) has already run by JAR-assembly time, the
artifact-producing task strips them from every `.class` entry as its final step — the plain
`jar` for a non-bundling consumer, `shadowJar` for a bundling one (it also cleans the relocated
library's classes). The loaders' own `@Mod` markers are runtime-load-bearing and are **not**
stripped. Library / loader-neutral JARs are **not** stripped either: a downstream consumer
scans the bundled library for `@InjectedInterface` (corpus #3 above), so a library must keep
it; a library JAR is never loaded directly, and the consumer's `shadowJar` strip removes the
markers from the relocated copy before it ships.

### 5.7. Constants Generation

Two tasks own this responsibility, both with explicit `@Input` declarations and a
single `@OutputDirectory` so they integrate cleanly with the configuration cache and
up-to-date checks:

- **`generateConstants`** — when generation is active, writes a Java source file at
  `{groupId}.{modId-as-dots}.generated.{className}` with one `public static final` field
  per registered key. Strings get `@NotNull`. The class is marked
  `@SuppressWarnings("unused")` and has a private no-arg constructor. `{className}`
  defaults to `"Constants"` on a single-project consumer or on an umbrella, and to
  `"{LoaderPascalCase}Constants"` on a per-loader subproject under an Allay umbrella —
  see §4.2 for the full default table and the cross-project flow that lets each loader
  pull the umbrella's generated `Constants.java` into its own source set. Umbrella
  output lives at `{umbrellaBuildDir}/generated/sources/java/constants-common/`;
  per-loader output at `{subprojectBuildDir}/generated/sources/java/constants/`. The
  umbrella's `Constants` omits the `LOADER` / `LOADER_VERSION` always-included fields
  (the umbrella is loader-agnostic; both fields stay reserved for the per-loader
  variant where they make sense).
- **`generateBundleInfo`** — always registered; emits one `BundleInfo` class per
  bundled library (derived from the resolved `libBundle` artifacts at execution
  time). Each one writes the library's build-time consumer-info contract class at
  `{libPackagePrefix}.gen.BundleInfo` (e.g. `me.roundaround.trove.gen.BundleInfo`)
  into `{buildDir}/generated/sources/java/bundle-info/{libGroup-as-path}/{libId}/gen/BundleInfo.java`.
  Fields restate the consumer mod identity values (`MOD_ID`, `GROUP_ID`, `VERSION`,
  `MINECRAFT_VERSION`, `FULL_VERSION`) so library code can read them at runtime.
  Each library ships its own stub of this class with library-relevant defaults so
  it remains compilable and runnable standalone; the plugin configures Shadow to
  exclude that stub from the bundled JAR so the generated version is the only one
  shipped (see §5.9). When `libBundle` is empty, the task is a no-op.

> **Why `BundleInfo` is not redundant with `Constants`.** The two classes carry
> overlapping identity fields but solve different problems:
>
> - `Constants` lives in the **consumer's** namespace
>   (`{groupId}.{modId-as-dots}.generated.Constants`). The consumer's own
>   source code references it directly by FQN, and its field values are
>   compiled into the consumer JAR.
> - `BundleInfo` lives in the **library's** namespace
>   (`{libPackagePrefix}.gen.BundleInfo`). The library is compiled
>   *standalone* — when Trove is published, no consumer exists yet, so its
>   source code cannot reference a consumer's `Constants` class by name.
>   Instead, the library reads its own `BundleInfo` via its own package
>   prefix and compiles against the in-tree stub. At consumer-build time,
>   Allay's Shadow step (§5.9) relocates `{libPackagePrefix}.*` →
>   `{groupId}.{modId}.{libId}.*`, so in the shipped JAR the library's
>   bytecode references `{groupId}.{modId}.{libId}.gen.BundleInfo` —
>   the plugin-generated version that holds the consumer's identity.
>   The library's stub is excluded from the shaded JAR.
>
> Replacing `BundleInfo` with `Constants` would force the library to know
> the consumer's `{groupId}.{modId}` at library-compile time, which is
> impossible by construction. Loader-specific identity (`LOADER`,
> `LOADER_VERSION`) lives only on `Constants` — a multi-loader-built
> library declares its loader axis at its own publish coordinates and
> doesn't need its consumer to inject that fact at runtime.

Both tasks declare `@OutputDirectory` of `{buildDir}/generated/sources/java/`. The
configurator wires the directory into the main source set lazily:

```java
mainSourceSet.getJava().srcDir(generateConstants);
mainSourceSet.getJava().srcDir(generateBundleInfo);  // when library active
```

`srcDir(TaskProvider)` registers an implicit dependency from `compileJava` on each
generator. No file is written at configuration time; the tasks run before
`compileJava` does, with proper up-to-date checks based on declared inputs.

### 5.8. Publishing

When Maven credentials are configured (`selfHostedMavenUser` + `selfHostedMavenPass`):

- A `maven` publication is registered with `groupId={group_id}`, `artifactId={mod_id}`,
  `version={full_version}`.
- `publishLocal` is registered, aliasing `publishMavenPublicationToMavenLocal`.
- After evaluation, the publication's primary artifact is wired:
  - For library mode or no-library projects: from the standard `java` software component.
  - For consumer projects bundling the library: from the relocated/shaded JAR task.

When `selfHostedMavenUrl` is **also** set (§3.2), an additional self-hosted remote
Maven repository is registered with `PasswordCredentials` pulled from the credential
properties, using `selfHostedMavenName` as the Gradle-side repo name (default
`"SelfHostedMaven"`). `publishRelease` is registered, aliasing
`publishMavenPublicationTo{selfHostedMavenName}Repository`. When `selfHostedMavenUrl`
is unset, no remote repo is registered and `publishRelease` is not available — the
plugin does not ship with a single-tenant default URL, so `publishLocal` is the only
publishing flow until the consumer opts into a remote.

Because the plugin targets Minecraft 26.1+, the publication contains exactly one
set of artifacts — the JAR built directly from `compileJava` (plus the standard
sources JAR). There is no separate remapped/intermediary publication, no
`:mappings`/`:intermediary` classifier, and no mappings-namespace metadata in
the published Gradle module. Consumers depending on a published mod consume the
artifact directly with no remap step.

### 5.9. Shaded JAR (Relocation)

Required only when the consumer project bundles the library. The standard `jar` task is
**disabled**, replaced by a relocating shadow-jar task that consumes the literal
`libBundle` configuration (AL-002 — was `{libId}Bundle`) and:

- **Includes** every library JAR's `.class` files and non-excluded resources.
- **Relocates** `{libPackagePrefix}.*` → `{groupId}.{modId}.{libId}.*` in `.class`
  files. This catches both the library's own classes and the plugin-generated
  `BundleInfo` class in the consumer's source set.
- **Rewrites resource paths** at copy time: any entry under `assets/{libId}/` is
  emitted under `assets/{modId}/` instead.
- **Excludes** files that `populateModResources` already handled, or that would
  otherwise duplicate / conflict with consumer-canonical files:
  - `assets/{libId}/lang/**` — entries are merged into the consumer's lang files at
    `populateModResources` time.
  - Library `*.mixins.json` files — renamed copies with rewritten `package` fields are
    emitted by `populateModResources`.
  - Library mod manifests inside any bundled JAR (`fabric.mod.json` for Fabric,
    `META-INF/neoforge.mods.toml` for NeoForge — the exclusion check matches by
    manifest filename, not by the library's literal name) — the consumer's manifest
    is canonical; the library is not a separately-loaded mod.
  - The library's stub `BundleInfo.class` — the plugin-generated version is canonical.
- **Rewrites text content** of any remaining `*.mixins.json` and mod-manifest
  resource entries to apply the same package-name relocation that Shadow applies to
  `.class` files. The shading plugin only rewrites bytecode; text resources are
  rewritten by a `doLast` step that opens the assembled JAR as a zip filesystem.
- **Merges** `META-INF/services/` files.
- **Includes** the project root's `LICENSE` file under the name `LICENSE_{modId}`.
- **Records** `Allay-Plugin-Version` in the JAR manifest.
- **Sets** the archive classifier to empty so the relocated JAR occupies the standard
  publish slot.

The `assemble` task is rewired to depend on the shaded JAR task instead of the standard
JAR task in this mode.

There is no source-extraction step and no copy-into-source-set step for the library;
the library is consumed as published binary artifacts. A consumer's IDE can attach the
sources JAR through standard Gradle dependency mechanics for navigation and debugging.

### 5.10. (Removed — variant builds)

The variant-builds feature was retired in favor of multi-subproject layouts:
build-axes that used to be variants graduate to "just another loader-style
subproject" (see SPEC §1.1, end of paragraph 2). Section number preserved so
cross-references in earlier published copies still resolve.

### 5.11. Dev World Preparation

`prepareDevWorld` initializes a working directory (default: `{projectDir}/run/`) for
in-development play sessions:

- **`options.txt`** — created or rewritten so a known set of keys hold known values
  (default: `overrideWidth: 1920`, `overrideHeight: 1080`, `soundCategory_master: 0.69`,
  `soundCategory_music: 0.0`, `narrator: 0`). When the file already exists, only those
  known keys are rewritten; other keys are preserved as-is. `narrator: 0` (Off) is the
  default so a stray F11 in development doesn't trigger the voice — a dev-world
  ergonomic.
- **`eula.txt`** — written as a Java `Properties` file with `eula=true`.

All behavior is gated by per-property toggles (`initializeOptionsTxt`, `overwriteOptionsTxt`,
`initializeEulaTxt`, plus per-value overrides for the five `options.txt` defaults).

### 5.12. Authenticated Dev Launches

Allay supports launching the dev game with a real Microsoft / Mojang account
identity, on every loader, via a build-time OAuth flow. The result is that
`runClient` keeps its placeholder identity (`--username Player --accessToken 0`)
for friction-free first launches, while `runClientAuthenticated` substitutes the
real cached identity at task-execution time. Both tasks are always registered
regardless of loader — the auth path is loader-agnostic by construction.

#### Account-management tasks

- **`allayLogin`** — runs the OAuth 2.0 Device Authorization Grant flow
  interactively from `stdout`. Prints a verification URI and 8-character user
  code, then polls Microsoft's token endpoint every ~5 s until the user
  completes sign-in or the device code expires (~15 min). On success: exchanges
  the resulting MS access token via Xbox Live → XSTS → Mojang to get a
  Minecraft session, then persists the credentials to
  `{gradleUserHome}/caches/allay/auth/credentials.json` with owner-only file
  permissions (0600 on POSIX, ACL trimmed to current user on Windows). Marked
  `notCompatibleWithConfigurationCache` because it prompts the user.
- **`allayLogout`** — deletes the cached credentials file. Subsequent
  `runClientAuthenticated` invocations then fail with an actionable "re-run
  `:allayLogin`" message.
- **`allayWhoami`** — prints the cached identity (gamertag + UUID) and the two
  token-expiry windows. No network access.

#### `runClientAuthenticated`

A sibling to the canonical `runClient`. Differences:

- Drops the placeholder `--username Player --accessToken 0` from the program
  args.
- Attaches an `AuthenticatedRunArgsProvider` to `getArgumentProviders()`.
- At task-execution time, the provider reads `credentials.json`, refreshes
  the Microsoft access token if it's past expiry (using the cached refresh
  token), re-does the XBL → XSTS → Mojang chain if needed, persists the
  updated tokens, and emits `--username {name} --uuid {uuid}
  --accessToken {mcToken} --userType msa`.
- Fails loud with "run `:allayLogin` once" if no credentials are cached.

#### IDE launch configs (§5.16)

`runClientAuthenticated` is emitted to IDEs as a **Gradle-task wrapper**, not
a direct JVM launch, so token refresh runs at task time rather than
baked-in-at-config-time:

- IntelliJ: `<configuration type="GradleRunConfiguration" factoryName="Gradle">`
  with `taskNames` set to `:runClientAuthenticated`. Debugger attach works via
  Gradle's daemon connector (`ExternalSystemDebugServerProcess=true`).
- Eclipse Buildship:
  `<launchConfiguration type="org.eclipse.buildship.core.launch.runconfiguration">`
  with `tasks` set to `:runClientAuthenticated`.
- VS Code: skipped (no first-class Gradle launch type in vanilla `launch.json`;
  users invoke `:runClientAuthenticated` via the integrated terminal or the
  vscode-gradle extension's task picker).

#### Security posture

- The Microsoft refresh token is the load-bearing long-lived secret (~90-day
  TTL). File-perm tightening (0600 / ACL) matches Prism Launcher and Mojang's
  official launcher fallback when keychain integration is unavailable.
- OS keychain integration (Windows Credential Manager / macOS Keychain /
  Linux libsecret) is intentionally out of scope for v1.
- The OAuth `client_id` shipped in `MicrosoftAuthClient.DEFAULT_CLIENT_ID` is
  a public Azure-registered app identifier — the Allay-owned app, which
  Microsoft has allowlisted for Mojang's `login_with_xbox` endpoint — and is
  not a secret to protect. An empty default would mean the Azure app GUID is
  unset; `:allayLogin` fails loud with that message until the constant is
  filled in. See `scripts/azure-app-setup.md`.

#### Predecessor

This replaces a Fabric-only runtime-mod approach (`com.ptsmods:devlogin`
+ a `clientWithDevLogin` sibling that added `--msa`) that the previous Allay
revision shipped. Build-time auth wins because the launcher process is no
longer involved — every loader's main class accepts the Mojang-style auth
args, so the same flow works on Fabric, NeoForge, and Forge without
shipping a runtime mod.

### 5.13. Updating Source-Tree Injected Interfaces

`updateInterfaceInjections` is a developer-invoked task that scans **source files** (not
bytecode) for `@InjectedInterface` and `@Mixin(...)` declarations, resolves which
interfaces should be injected into which target classes, and writes the result directly
into the source mod manifest under the active loader's interface-injection key:

| Loader | Manifest | Interface-injection location |
|---|---|---|
| Fabric | `fabric.mod.json` | inline at `custom.loom:injected_interfaces` (slashed FQNs, target → interfaces) |
| NeoForge | `META-INF/neoforge.mods.toml` | `interfaceInjections = "META-INF/interface_injections.json"` key on the `[[mods]]` entry, with the JSON sidecar carrying the same target → interfaces map |
| Forge | `META-INF/mods.toml` | same `interfaceInjections` key + sidecar layout as NeoForge |

This is a workaround for a chicken-and-egg problem: compilation depends on the
interface-injection patch having already been applied to the game JAR (so that
referenced injected methods exist on game classes), but interface injection is declared
in the manifest, which is otherwise generated post-compilation. By updating the
manifest from sources, `updateInterfaceInjections` makes the data available to the
next build's game-JAR-prep step (§5.15). The task also invalidates Allay's
game-artifact cache for the patched JAR so the changes take effect on the next build.

The source-level scan parses imports, package, class declarations, `@Mixin(value=…)`
targets, and `implements` clauses with simple regexes. It is intentionally lightweight
and does not require a working compilation. The scan itself is loader-agnostic; only
the writer that drops the resolved entries into the manifest is per-loader.

A re-implementation targeting a different toolchain may not need this task at all — it
is only required if the loader's interface-injection mechanism is declared in the manifest
*and* its toolchain reads that manifest before compilation.

### 5.14. Mod Hosting Platform Publishing

In addition to Maven publishing (§5.8), the plugin publishes the consumer mod to public
mod hosting platforms — currently **Modrinth** and **CurseForge** — and manages the
published artifact's lifecycle on those platforms after upload. This is the path that
replaces the user's manual "publish-to-self-hosted-Maven, download, test, then click
through each platform's UI" loop.

Three workflows are supported, each invocable independently:

1. **Initial upload** of a new version (the JAR + metadata).
2. **Compatibility update** of an already-published version, when the mod is later
   confirmed compatible with newer game versions without code changes.
3. **Description refresh** of the project page from a markdown source, decoupled
   from version uploads.

Configuration lives in the `modrinth { }`, `curseforge { }`, and `release { }` DSL
blocks (§4.6–4.8). Credentials come from the project properties `modrinth_token` and
`curseforge_token` (§3.2). A platform whose `projectId` is unset is silently skipped
by every workflow; a platform whose token is unset but `projectId` is set causes its
tasks to fail with an explicit "missing credential" message.

#### Workflow 1: Initial upload

For each configured-and-credentialed platform:

1. **Resolve the artifact set:**
   - The primary JAR — the shaded JAR when bundling the library (§5.9), otherwise
     the standard `jar` output.
   - Optionally a sources JAR, gated by `release.sourcesJar` (default `false`).
2. **Compose version metadata:**
   - **Display name:** `{modName} {fullVersion}`. Additional attachments append
     ` ({label})` to disambiguate (e.g. `(sources)` for the sources JAR).
   - **Version number:** `{fullVersion}`.
   - **Game versions:** from `release.gameVersions`, defaulting to `[minecraftVersion]`.
   - **Loaders:** from `release.loaders`, defaulting to the plugin's loader.
   - **Version type:** from `release.versionType`, defaulting to a value inferred from
     the mod version (`-alpha` → `alpha`, `-beta` → `beta`, else `release`).
   - **Changelog:** the contents of `release.changelogFile` if set; otherwise empty.
     Markdown is preserved.
   - **Dependencies:** from the platform's `dependencies { … }` sub-block.
3. **Upload** to the platform's API.
4. **Cache** the returned version/file ID in `{cache}/release/published-versions.json`
   keyed by `{platform}:{fullVersion}` so subsequent compatibility-update or
   description-refresh runs can reference the published artifact without re-querying.

The two platforms run in parallel where practical. Platform failures are reported
independently — a CurseForge failure does not roll back a successful Modrinth upload,
and vice versa. The task exits non-zero if any configured platform fails.

#### Workflow 2: Compatibility update

A published version's game-version compatibility list can be updated retroactively, so
that a 26.1-targeted mod confirmed compatible with 26.1.1 and 26.1.2 (after release-time
manual testing) can have those entries appended without re-uploading the JAR.

Invocation accepts game-version arguments and an optional version selector:

```sh
./gradlew updateCompatibility \
  --add-version=26.1.1 --add-version=26.1.2 \
  --version=1.0.0+26.1
```

- `--add-version=X` (repeatable) — game versions to merge into the existing list.
- `--remove-version=X` (repeatable) — game versions to remove from the existing list.
- `--replace` — replace the existing list entirely with the supplied `--add-version`
  arguments instead of merging.
- `--version=X` — the published version to update; defaults to the current build's
  `fullVersion`. Allows updating prior releases without checking out their source.
- `--platform=modrinth|curseforge|all` — restricts the operation to one platform;
  defaults to `all`.

For each in-scope platform:

- **Modrinth:** the plugin issues `PATCH /v2/version/{id}` with the merged
  `game_versions` field (after reading the current value to compute the merge). The
  version ID is resolved from the local cache file or by querying the project's
  versions list.
- **CurseForge:** when CurseForge's public API supports patching a file's game-version
  list, the plugin issues the equivalent request. When it does not, the plugin emits
  a warning that names the published file, lists the new game-version set, and points
  to the CurseForge UI page for manual edit. The Modrinth update is unaffected.

The task surfaces partial successes clearly — e.g., "Modrinth updated; CurseForge
requires manual edit at <url>" — rather than failing the whole invocation.

#### Workflow 3: Description refresh

The project page's long-form body is rebuilt from a markdown source and uploaded to
each configured platform.

1. **Source resolution.** The file is taken from `release.descriptionFile`. Default:
   `README.md` at the project root, if it exists.
2. **Token expansion.** `${MOD_ID}`, `${MOD_NAME}`, `${VERSION}`, `${MINECRAFT_VERSION}`,
   `${FULL_VERSION}`, and `${GROUP_ID}` are expanded against the build context (same
   tokens as `populateModResources`, plus `${MOD_NAME}`).
3. **Trim markers.** The file is filtered through HTML-comment-delimited markers so a
   single `README.md` can serve both GitHub and the mod page:
   - `<!-- modpage:hide -->` ... `<!-- /modpage:hide -->` — block stripped on upload.
   - `<!-- modpage:only -->` ... `<!-- /modpage:only -->` — block kept on upload; if at
     least one such marker pair appears in the file, only content inside such pairs is
     uploaded (the rest is dropped).
   - The markers themselves are stripped from the output.
4. **Upload.**
   - **Modrinth:** `PATCH /v2/project/{id}` with the new `body`. The platform's
     dependencies (§4.6) and any other static project metadata are sent alongside,
     keeping them in sync with the DSL.
   - **CurseForge:** when CurseForge's public API supports updating the project body,
     the plugin issues the equivalent request. When it does not, the plugin writes the
     processed markdown to `{buildDir}/release/curseforge-description.md` and emits a
     log line directing the user to paste it into the CurseForge UI.

Description refresh does not require a current build to exist on disk and does not
depend on `assemble`. It can be run at any time and uploads whatever the current
description file resolves to.

#### Combined task

A `publishMod` task chains the upload (workflow 1) followed by the description refresh
(workflow 3) for all configured platforms. It depends on `assemble` so the artifacts
exist. Compatibility updates (workflow 2) are not part of `publishMod` because they
target *prior* versions, not the current build.

#### Platform parity caveats

Modrinth has a fully-featured public API for all three workflows. CurseForge's public
API has historically had a narrower surface, particularly for post-upload edits.
The plugin's contract is:

- All three workflows must succeed against Modrinth when configured.
- All three workflows are best-effort against CurseForge.
- Where a CurseForge operation is not supported by the public API, the plugin must
  emit an actionable warning (with the project URL and the data the user needs to
  paste) and continue rather than failing the build.

A re-implementation may target additional platforms (GitHub Releases, NeoForge mod
listings, etc.) by following the same three-workflow shape: upload, retroactive
metadata patch, description refresh.

### 5.15. Game artifact resolution

Allay performs game-artifact resolution itself rather than delegating to an upstream
mod-toolchain plugin. The pipeline is a graph of tasks, each with explicit inputs and
outputs, that turns a `minecraft_version` property into a populated `minecraft`
configuration plus an asset/native-library tree the launcher can consume.

#### Pipeline tasks

1. **`fetchVersionManifest`** — downloads Mojang's `version_manifest_v2.json`
   (the index of all game versions). Cached locally by ETag. Output:
   `{cache}/game/version_manifest_v2.json`.
2. **`fetchVersionMetadata`** — given the manifest and the `minecraft_version`
   property, downloads the per-version JSON (which declares libraries, asset index,
   downloads, JVM args, main class). Cached by SHA-1. Output:
   `{cache}/game/versions/{version}/version.json`.
3. **`fetchGameJars`** — given the version metadata, downloads the client and server
   JARs from Mojang's CDN, verifies SHA-1 against the metadata, and places them under
   `{cache}/game/versions/{version}/client.jar` and `.../server.jar`.
4. **`resolveGameLibraries`** — parses the version metadata's `libraries` array and
   adds each entry to the Mojang libraries Maven configuration. Honors per-platform
   `os`/`arch` rules so native libraries only resolve for the running JVM's platform.
   The resolved files are wired onto the `runtimeOnly` configuration. Native-library
   archives also feed into `extractNatives`.
5. **`fetchAssetIndex`** — downloads the asset index JSON pointed at by the version
   metadata. Output: `{cache}/game/assets/indexes/{indexId}.json`.
6. **`fetchAssets`** — downloads each asset object referenced by the asset index,
   placing them in the Mojang-conventional layout
   `{cache}/game/assets/objects/{2-char-prefix}/{full-hash}`. Hash-verifies each.
   Concurrent downloads via the worker API; up-to-date checks per object.
7. **`extractNatives`** — extracts platform-specific native libraries from the
   resolved native JARs into `{cache}/game/natives/{version}/{platform}/`. The
   directory feeds the run-config generator's `-Djava.library.path` argument.
8. **`patchGameJarForInjection`** *(conditional)* — when the FMJ declares
   `loom:injected_interfaces` (or the loader-equivalent) and the loader requires
   the patch to be baked into the game JAR before launch, this task copies the game
   JAR into a per-build location and applies the interface-injection patch. Most
   loaders apply interface injection at runtime instead, in which case this task is
   not registered.

The `minecraft` configuration is populated from `fetchGameJars`'s output. Tasks that
need the game JAR (e.g. `processAnnotations` for game-class scanning, the run-config
generator) declare it as an `@InputFile`.

#### Caching

The cache directory `{cache}/game/` is shared across builds in the same Gradle user
home — the manifest, version JSONs, game JARs, and asset objects are content-addressed
and reusable. Native extraction and JAR patching are per-build (and per-platform for
natives) but cheap to redo. The `cleanGameArtifacts` task wipes the entire game cache.

#### Hash verification

Every download declares its expected SHA-1 from the upstream manifest as a task
`@Input`. Mismatches fail the build with a clear error. Allay does not silently retry
or fall back; an unexpected hash is treated as either tampering or upstream
corruption and is surfaced immediately.

### 5.16. Run configuration generation

Allay generates IDE run configurations directly. This eliminates the dependency on an
upstream toolchain plugin's run-config registry and lets Allay control the produced
artifacts (file format, paths, JVM args) precisely.

#### Run configurations produced

For every consumer mod project, Allay generates by default:

- **`client`** — launches the loader's client entry point in the dev world directory
  with placeholder identity (`--username Player --accessToken 0`).
- **`server`** — launches the loader's server entry point in the dev world directory.
- **`runClientAuthenticated`** — sibling to `client` that substitutes a real
  Microsoft / Mojang identity from the cache populated by `:allayLogin`
  (§5.12). Loader-agnostic. Emitted to IDEs as a Gradle-task wrapper rather
  than a direct JVM launch so token refresh happens at task-execution time.

Each run config is composed of:

- **Main class** — loader-specific, with two distinct discovery paths:
  - Fabric: `net.fabricmc.loader.impl.launch.knot.KnotClient` /
    `net.fabricmc.loader.impl.launch.knot.KnotServer` — the main class IS the
    launcher. Looked up via the active `LoaderProfile`.
  - NeoForge (26.1+): `net.neoforged.fml.startup.Client` /
    `net.neoforged.fml.startup.Server`. The pre-26.1 `BootstrapLauncher`
    chain is gone — `fml.startup.Client` does the modular-layer dance
    internally and isn't even on `runtimeClasspath` anymore. The
    authoritative source is the userdev `config.json`'s
    `runs.{client,server}.main` field; the `LoaderProfile` strings are a
    fallback for environments where the userdev artifact can't be
    resolved (functional tests, network-offline). When userdev parses
    cleanly, its main class wins.
  - Forge: `cpw.mods.bootstraplauncher.BootstrapLauncher` with
    `--launchTarget` (`forgeclientuserdev` / `forgeserveruserdev`).
    Unlike NeoForge 26.1+, Forge has not migrated to a
    `fml.startup.{Client,Server}` entry point — the BootstrapLauncher
    chain remains Forge's canonical userdev launcher. The userdev
    `runs.{client,server}` block is still consulted for the jvmArgs /
    args / props / env around it; the main class itself comes from
    `LoaderProfile` rather than userdev.
- **Classpath** — the game JAR + Mojang libraries + loader libraries + consumer mod
  output (`classes/java/main` and `resources/main`) + any include-jar mods. Computed
  lazily from configuration outputs. Loader-agnostic at the FileCollection level.
- **JVM args** — heap settings (default `-Xmx2G`), `-Djava.library.path` pointing
  at the native-extraction dir, the active loader's "development mode" property
  (`-Dfabric.development=true` for Fabric, `-Dfml.production=false` for
  NeoForge/Forge), plus any JVM args from the
  userdev `runs.{client,server}.jvmArgs` array (NeoForge 26.1+ requires
  `--enable-native-access=ALL-UNNAMED`, `--add-opens java.base/java.lang.invoke=
  ALL-UNNAMED`, etc. — without them `fml.startup.Client` fails to launch).
- **System properties** — populated from the userdev `runs.{client,server}.props`
  map (NeoForge 26.1+ ships `java.net.preferIPv6Addresses=system` and
  `neoforge.enableGameTest=true` here). Applied via `JavaExec.systemProperty`.
- **Program args** — Fabric: the legacy Mojang-vanilla-launcher arg shape
  (`--gameDir`, `--assetIndex`, `--username`, `--accessToken`, `--versionType`,
  `--version`, `--assetsDir`). NeoForge/Forge with userdev present: every arg
  comes from the `runs.{client,server}.args` list, which contains
  `{token}` placeholders (`{asset_index}`, `{assets_root}`, `{source_roots}`,
  `{natives}`, `{mc_version}`) that Allay resolves at task-execution time.
  The legacy hand-rolled args are intentionally NOT added on the userdev path:
  `fml.startup.Client` doesn't accept `--gameDir` / `--username` /
  `--accessToken` / `--versionType`, and its `--version` slot holds the
  loader version (already in the userdev args list). NeoForge 26.1+ also
  drops the `--launchTarget` prefix — `fml.startup.Client` doesn't accept
  it. Forge keeps the prefix because `BootstrapLauncher` requires it.
- **Working directory** — `{projectDir}/run/`.
- **Environment variables** — populated from the userdev `runs.{client,server}.env`
  map. NeoForge 26.1+ uses `MOD_CLASSES = {source_roots}` to point the loader
  at the consumer's compiled-classes + processed-resources directories
  (separated by the platform path separator). The token resolves at task-
  execution time so configuration cache entries store unresolved templates.

#### Dev-run mod delivery — Option B (uniform shaded)

For the **Gradle `JavaExec` run tasks** (`runClient` / `runServer` and the
`runClientGameTests` / `runServerGameTests` siblings), the consumer mod is delivered the same way
on **all three loaders**: the built mod JAR is staged into `<runDir>/mods/`, where each
loader's production mods-folder locator discovers it in dev (Forge + NeoForge
`ModsFolderLocator`, fabric-loader `DirectoryModCandidateFinder` — all scan
`<gameDir>/mods` with no dev-mode gate). Bundling consumers stage the relocated
`shadowJar`; non-bundling ones stage the plain `jar`. This replaces an earlier
asymmetry where only Forge staged the real (relocated) jar while Fabric/NeoForge ran
loose **unrelocated** classes via `-Dfabric.classPathGroups` / `-Dfml.modFolders`.
Because the mod version is part of the archive filename, each staging step first
**prunes any prior-version jar of the same artifact** from `<runDir>/mods/` (matched
by archive stem + classifier, version segment differing) before copying the fresh
jar in — otherwise a version bump leaves the old jar beside the new one and every
loader's locator boots both as duplicate copies of the mod. The consumer jar
(no classifier) and the `gametestShadowJar` (`-gametest` classifier) share a base
name but live side by side, so the prune keys on the classifier and each removes
only its own stale versions (`RunModsStaging`). Consequences:

- Every loader's dev run now exercises the same shading / relocation the **shipped**
  jar uses — a relocation, mixin-remap, or AT bug surfaces in dev on any loader, not
  just silently in production.
- On Fabric the run classpath additionally drops `libBundle` (by version-stripped base
  name): those raw, unrelocated library jars are shaded *inside* the staged jar, so
  leaving them on the classpath would re-register each as a peer mod and double-apply
  its mixins.
- The game-test harness reaches the run as its own relocated, staged test mod
  (§5.22.5) rather than loose on the classpath.

The IDE run-config forms below still describe the loose source-output classpath; the
canonical, run-and-tested path is the `JavaExec` form (aligning the IDE forms to
Option B staging is a follow-up — the maintainer launches via `./gradlew runClient`).

#### Output formats

Run configurations are written in formats appropriate to each IDE / launcher:

- **IntelliJ:** `.idea/runConfigurations/{name}.xml` files. Allay writes these
  directly when it detects an `.idea/` directory.
- **Eclipse:** `.eclipse/launches/{name}.launch` files when an Eclipse `.project` is
  present.
- **VS Code:** entries appended to `.vscode/launch.json` when a `.vscode/` directory
  is present.
- **Gradle:** `JavaExec` tasks named `runClient`, `runServer`, etc., always present
  regardless of IDE detection, so `./gradlew runClient` works in any environment.

The `JavaExec` form is canonical — every other form is generated to invoke the same
classpath and arguments. IDE-specific generation is best-effort and uses a
**marker-based merge policy**:

- IntelliJ + Eclipse: each generated file carries an `<!-- allay:managed -->` XML
  comment as its first child. On re-runs, Allay overwrites a file only when that
  marker is present; if a user removes the comment to take ownership, Allay leaves
  the file alone afterwards.
- VS Code: each generated entry in `launch.json` carries an `"_allay": "managed"`
  field. Allay refreshes only entries that carry the marker; entries without it are
  left untouched even if the `name` happens to collide.

This lets Allay propagate updated JVM args / env vars / main classes to fresh
checkouts and managed configs while still respecting the standard "drop the marker
to take ownership" escape hatch.

#### Tasks

- **`generateRunConfigs`** — produces the IDE run-config files. Idempotent and
  cacheable; re-runs only when its declared inputs (loader info, game artifacts,
  dev-world dir) change.
- **`runClient`**, **`runServer`** — `JavaExec` tasks that launch the configured
  client/server. Depend on `assemble`, `fetchAssets`, `extractNatives`, and the
  standard run-config inputs.

A re-implementation may target additional IDEs by following the same shape: a single
authoritative `generateRunConfigs` task, plus optional IDE-specific writers that
share its inputs.

### 5.17. Class tweakers and access transformers

Mod loaders ship a mechanism for tweaking compiled JVM classes at load time —
visibility widening, final stripping, interface injection, enum extension.
Each supported loader has its own native file format, manifest hook, and
conventional path:

| Loader | Native file | Manifest hook | Format |
|---|---|---|---|
| Fabric | `{modId}.classtweaker` (JAR root) | top-level `accessWidener` field in `fabric.mod.json` (single-string filename — the key name is historical and Fabric kept it for backwards compatibility) | Fabric Loader's `classTweaker v1 official` text format |
| NeoForge / Forge | `META-INF/accesstransformer.cfg` | root-level `[[accessTransformers]]` array with `file = "..."` | Forge AT text format |

Because Minecraft 26.1+ ships with non-obfuscated names, both formats reference
plain Mojang class / field / method names directly. There is no remap step —
SPEC §1.2's "no mappings / no remapping" non-goal still holds because the
names never change between author time and runtime.

Allay's surface is a **single source format — Fabric's
`classTweaker v1 official`** (formerly called access wideners; Fabric extended
the grammar with interface injection and enum extension and renamed the file
extension accordingly — see Fabric's
[Class Tweakers docs](https://docs.fabricmc.net/develop/class-tweakers/)).
Consumers (and libraries) author one `.classtweaker` file regardless of which
loader they target; Allay copies it through verbatim for Fabric and
translates the AT-expressible subset to AT for NeoForge / Forge. This keeps
the declaration source in the same shape across loaders, parallel to how
`@Entrypoint` and `@Mixin` annotations stay loader-neutral while
PopulateModResources emits each loader's native manifest hooks.

#### 5.17.1. Source file

Consumers author `src/main/resources/{modId}.classtweaker` in standard Fabric
Class Tweaker v1 official format:

```
classTweaker v1 official
# Lines starting with '#' are comments. Trailing comments after a directive
# are allowed.

# Widen visibility to public.
accessible class net/minecraft/client/gui/screens/Screen
accessible field net/minecraft/client/Minecraft window J
accessible method net/minecraft/world/entity/Entity tick ()V

# Strip final (extendable on class/method, mutable on field).
extendable class net/minecraft/world/entity/Entity
mutable field net/minecraft/client/Minecraft running Z
extendable method net/minecraft/world/entity/Entity tick ()V

# Inject an interface into an existing class.
inject-interface net/minecraft/world/level/material/FlowingFluid com/example/mymod/BucketEmptySoundGetter

# Add a constant to an existing enum.
extend-enum net/minecraft/world/inventory/RecipeBookType MYMOD_RECIPE_BOOK_TYPE

# Transitive variants propagate the modification to mods that depend on
# this one (Fabric-only feature; silently dropped on NeoForge / Forge).
transitive-accessible class net/minecraft/world/entity/Player
```

Library authors use the same format at
`src/main/resources/{libNamespace}.classtweaker`.

The header MUST be `classTweaker v<version> official`. v1 is the current
shipping spec. The namespace MUST be `official` — under SPEC §1.2 the file
references the same Mojang names the runtime sees, and `official` is the
Fabric Class Tweakers convention for that namespace.

The file is the single source of truth — consumers do NOT author
`META-INF/accesstransformer.cfg` directly even when targeting NeoForge or
Forge. Class tweakers ARE the bridge.

#### 5.17.2. Translation

For Fabric, Allay copies the source `.classtweaker` file verbatim
from `src/main/resources/{modId}.classtweaker` to the populate output
directory at the same path. The header and entries are preserved as-is, so
the Fabric-only directives (`inject-interface`, `extend-enum`, the
`transitive-` prefix) reach the loader as authored.

For NeoForge and Forge, Allay parses the class tweaker directives and emits
AT lines at `META-INF/accesstransformer.cfg`:

| Class Tweaker directive | AT line |
|---|---|
| `accessible class X` | `public X` |
| `extendable class X` | `public-f X` |
| Both for the same class | `public-f X` (merged; AT cannot strip-final without changing visibility) |
| `accessible field X y D` | `public X y` |
| `mutable field X y D` | `public-f X y` |
| Both for the same field | `public-f X y` |
| `accessible method X y D` | `public X y(D)` |
| `extendable method X y D` | `public-f X y(D)` |
| Both for the same method | `public-f X y(D)` |
| `inject-interface X I[<sig>]` | **skipped** — no AT analog (see §5.17.7) |
| `extend-enum X NAME` | **skipped** — no AT analog (see §5.17.7) |
| `transitive-` prefix on anything | prefix dropped; the underlying directive still emits if AT-supported |

Class names convert from class tweaker slash notation to AT dot notation.
Methods concatenate the descriptor onto the name (`tick ()V` → `tick()V`).
Entries emit in declaration order; duplicates (same target + member +
descriptor + flag set) are deduped silently.

AT-side asymmetry: AT cannot strip `final` without also setting visibility,
so a `mutable` / `extendable` directive — even when it lacks a paired
`accessible` directive — emits `public-f` on AT. The asymmetry is rare in
practice (the vast majority of widening is "make public") and consistent with
how existing Fabric / NeoForge interop tools handle the case.

#### 5.17.3. Manifest patching

Allay patches the active loader's manifest at `populateModResources` time
based on whether the output file landed:

- Fabric: add a top-level `accessWidener: "{modId}.classtweaker"` field
  to `fabric.mod.json`. Fabric kept the `accessWidener` JSON field name
  for backwards compatibility even after renaming the file format to
  "class tweakers"; the field value points at the `.classtweaker` file.
- NeoForge / Forge: append a root-level `[[accessTransformers]]` array entry
  with `file = "META-INF/accesstransformer.cfg"` to the TOML manifest.

A consumer-authored field with the same key is left untouched — same
"consumer's choice wins" tie-breaking the rest of the patcher uses.

#### 5.17.4. Source-file exclusion on NeoForge / Forge

For Fabric, the consumer's `{modId}.classtweaker` is BOTH the build-time
source AND the runtime artifact; it ships in the JAR via the standard
processResources path.

For NeoForge / Forge, the source `.classtweaker` is a build-time input only.
The loader reads `META-INF/accesstransformer.cfg` and would ignore a class
tweaker file. To avoid shipping a dead resource, Allay excludes
`{modId}.classtweaker` from `processResources` on NeoForge / Forge builds.

#### 5.17.5. Library merging

When the consumer's project bundles a library by declaring deps on the
`libBundle` configuration, Allay walks each bundled JAR for
`{libNamespace}.classtweaker` (the library's class
tweaker source). Library entries are parsed and unioned with the consumer's
class tweaker model; the union is translated (or copied through for Fabric)
to the consumer's loader-native output. The merged file replaces both
sources in the populate output directory.

Library originals (`{libNamespace}.classtweaker` in each bundled JAR) are
excluded from Shadow output via the same scoped exclude block as
`*.mixins.json` (SPEC §5.4 step 5) so the final shaded JAR contains only the
consumer's merged native file.

Consumer entries win on canonical-key collisions (same target + member +
descriptor) — matching SPEC §5.4's "consumer wins" direction for lang / mixin
merging.

Allay's library-bundling scope assumes libraries are also built with Allay
(per SPEC §5.4), so a bundled library always ships a `.classtweaker` source
rather than a hand-authored `META-INF/accesstransformer.cfg`. Bundling a
non-Allay NeoForge / Forge library that only ships AT is out of scope for v1.

#### 5.17.6. Library mode

A library project that opts in via `libraryMode()`:

- Authors its tweaking declarations at
  `src/main/resources/{libNamespace}.classtweaker`.
- Ships the `.classtweaker` source file in the published JAR (it flows
  through via the standard processResources path; libraries publish only
  the source format since consumers translate at bundle time).
- Does NOT get an `accessWidener` / `accessTransformers` field on its own
  manifest. Declaring it at the library level would be misleading — the
  library is meant to be bundled, and the consumer's manifest is canonical.

#### 5.17.7. Fabric-only directives

Three Class Tweaker directives have no Forge / NeoForge AT analog and are
silently dropped from the AT-side output:

- **`inject-interface`** — adds a Java interface to a target class at load
  time. AT has no equivalent. NeoForge / Forge expose interface injection
  through a separate manifest mechanism (`interfaceInjections = "sidecar.json"`
  on the TOML `[[mods]]` entry, with a sidecar JSON listing target → interfaces
  mappings). Allay's existing source-code path — `@InjectedInterface` on a
  Java interface declaration — produces the right output for all three
  loaders via the SPEC §5.13 / §5.5 step 4 pipeline. Use that route for
  cross-loader interface injection. The class-tweaker `inject-interface`
  directive only takes effect on Fabric.
- **`extend-enum`** — adds a constant to an existing enum at load time.
  AT has no equivalent and there's no cross-loader Allay surface for this
  yet. Use only when targeting Fabric, or implement a per-loader
  registration path in your own code for the values you care about.
- **`transitive-` prefix** — propagates the modification to mods that depend
  on this one. AT has no concept of transitivity. The prefix is silently
  dropped on the AT side; the underlying directive still emits if it's
  AT-supported.

Allay does NOT apply the transforms — the loader's runtime is responsible
for that. The plugin's surface is purely "read the consumer's
`.classtweaker`, merge from library `.classtweaker`s, copy through or
translate to the active loader's native, declare in the manifest, exclude
library originals from Shadow output."

### 5.18. Game-source decompilation

Allay generates Vineflower-decompiled Minecraft sources for IDE
attachment. There are two cooperating tasks, split along the line of
"is the output portable across projects, or specific to this one":

#### 5.18.1. `genGameSources` — shared global cache (AL-011)

Decompiles the Mojang client JAR via Vineflower as a forked JVM and
writes the resulting sources JAR to Allay's per-Gradle-user-home cache:

```
{gameCache}/sources/{minecraftVersion}/client.jar
```

Hoisted onto the root project the same way `fetchGameJars` and friends
are (§5.15). Every Allay-using project on the machine — and every loader
subproject in a multi-loader build — shares one decompile pass, since
the output is keyed only by Minecraft version and the inputs (game JAR,
Mojang library JARs) are likewise machine-shared.

Vineflower runs against a dedicated `vineflower` configuration on the
root project, with a `mavenCentral()` repository scoped via a content
filter to the `org.vineflower` group. The dep stays off the plugin's
own implementation classpath; the configuration is materialized only
when `genGameSources` runs.

Bytecode-inclusive output (Vineflower's `-iib=1`) matches what Loom's
`genSources` produces — IDE features that present synthetic / bridge
methods work without round-tripping the original bytecode.

The shared cache is also the canonical location external tooling
(Claude Code, manual `grep`, etc.) should consult when it needs to
inspect Mojang source context for research.

#### 5.18.2. `genPatchedGameSources` — project-local patched cache (AL-012)

Takes the raw sources JAR from `genGameSources` and rewrites the
entries whose class FQN matches any of:

- An interface-injection target from THIS project's `@InjectedInterface`
  declarations (resolved via the same source scanner
  `updateInterfaceInjections` uses).
- A Class Tweaker directive owner from THIS project's
  `src/main/resources/{modId}.classtweaker` (when present).

Output:

```
{projectDir}/.gradle/allay/game/versions/{minecraftVersion}/client-sources.jar
```

Per-project — every consumer's `@InjectedInterface` / `.classtweaker`
set is different, and a multi-loader build genuinely needs one patched
output per loader subproject.

**File-naming convention.** The output filename mirrors Fabric Loom's
`<jarbase>-sources.jar` convention. Loom places the decompiled sources
JAR beside the mapped Minecraft JAR in its per-project cache, named so
IntelliJ's stock "Choose Sources..." file dialog defaults to it; the
user clicks once and IntelliJ caches the attachment for subsequent
sessions. Allay adopts the same convention so consumers don't have to
learn anything new — and so the same "click once" UX works across
every IDE that honors the JetBrains/Eclipse `<jar>-sources.jar`
sibling pattern.

**Per-project game-cache shadow.** The output lives under
`.gradle/allay/game/versions/{version}/` (a per-project shadow of
the shared `{gameCache}/versions/{version}/` directory), not under
a side-bucket like `.gradle/allay/sources/`. This pre-positions the
naming so AL-015's eventual patched bytecode JAR can land alongside
as `client.jar` and the `(client.jar, client-sources.jar)` pair
exists in a single directory — Loom's strict sibling layout. Until
AL-015 lands, the directory holds only the sources JAR; the compile-
classpath bytecode JAR continues to come from the shared
`{gameCache}/versions/{version}/client.jar`.

**Why not an IDE-specific wiring.** Loom deliberately ships zero
`idea {}` / `eclipse {}` source-attachment code and zero coupling to
the Minecraft Development IntelliJ plugin (which provides Mixin
syntax support, run-config helpers, and color refs, but does not
manage classpath source attachments). The convention IS the
mechanism, and Allay mirrors that decision — every IDE that imports
Gradle projects already knows the `-sources.jar` sibling convention
through stock JetBrains/Eclipse/JDT behavior. Adding Allay-specific
IDE wiring would buy duplicated functionality at the cost of a
maintenance surface that breaks with each new IDE version.

The patcher (`JavaSourcePatcher`) is regex-driven, same trade-off
`SourceFileScanner` takes: surgical line-level rewrites on Vineflower's
fairly consistent output, fast enough to run on every `genPatchedGameSources`
invocation, and best-effort on pathological inputs. Specifically:

| Edit | What gets rewritten |
|---|---|
| Interface injection / `inject-interface` | Add `implements {iface}` to the target class declaration + matching `import` line. |
| `accessible class` | Top-level class declaration's visibility modifier promoted to `public`. |
| `accessible field/method` | Member declaration's leading visibility modifier promoted to `public`. |
| `extendable class/method` | `final` stripped from the matching declaration line. |
| `mutable field` | Same, for the field declaration. |
| `extend-enum` | Marker comment inserted near the top of the file (Vineflower's enum output doesn't lend itself to safe constant insertion without breaking the source view). |

Each operation is idempotent — patching twice produces the same output.
Non-Java entries in the source JAR pass through bit-identically.

A small text report at
`{projectDir}/.gradle/allay/game/versions/{minecraftVersion}/report/patched-sources.txt`
records the (target → interfaces) edges and Class Tweaker entries the
patcher applied, so the consumer can diff it against the source
manifest.

#### 5.18.3. What this is NOT

- **Not bytecode patching.** AL-015's `patchGameJarForInjection`
  (SPEC §5.19) is the bytecode-level path that fixes the compile-time
  cast wart by widening access flags and injecting interfaces directly
  on the class file. `genPatchedGameSources` operates on .java text
  ONLY, for IDE navigation — it never touches the compile classpath.
- **Not a remap step.** Minecraft 26.1+ ships with non-obfuscated names
  (SPEC §1.2); the sources reference real Mojang names verbatim. There
  is no mapping translation between input and output.
- **Not invalidating on Class Tweaker / interface-injection changes
  alone.** Gradle's task-input tracking covers source-file changes;
  edits to the source manifest's interface-injection section don't
  re-trigger `genPatchedGameSources` because the task derives its plan
  from sources directly, not from the manifest.

### 5.19. Compile-time game JAR patching

Consumer code references widened fields / injected interface methods
without explicit casts only if the Java compiler sees the modified
contracts; until those edits exist in the bytecode the compiler reads,
every consumer call site needs a manual cast or reflection. AL-015's
`patchGameJarForInjection` closes that gap by producing a compile-time
view of the Mojang client JAR with the consumer's directives baked
into class signatures.

This mimics Fabric Loom's compile/runtime classpath split: the
patched JAR goes on `compileOnly` (Java compiler sees the modified
contracts). The runtime JAR on `runtimeOnly` is loader-dependent —
Fabric runs against the raw Mojang JAR plus runtime access-widener
transforms its loader applies at class load; NeoForge and Forge run
against a JAR that's been binpatched + access-transformed at build
time by their respective build tools (NeoGradle / ForgeGradle /
ModDevGradle). Allay re-implements those tools' dev-launch pipeline
in-house — see §5.20, which covers both the source patch / decompile
chain (for IDE source attach) and the binary patch / bytecode AT
chain (for the actual runtime jar).

#### 5.19.1. `patchGameJarForInjection` task

Walks the raw client JAR entry-by-entry, applies signature-level ASM
edits to each `.class` file via {@code GameJarPatcher}, and copies
non-`.class` resources through bit-identically. Inputs:

| Input | Source |
|---|---|
| `rawClientJar` | `fetchGameJars` output (hash-verified Mojang download, SPEC §5.15). |
| `sourceRoots` | The main source set's user-authored Java srcDirs. Generated-source dirs under `{buildDir}` are filtered out (the patcher only cares about `@InjectedInterface` / `@Mixin` declarations the consumer wrote — never the generated `Constants.java` or `BundleInfo.java`). |
| `classTweakerSource` | `src/main/resources/{modId}.classtweaker` (auto-detected). Optional. |

Output: `{projectDir}/.gradle/allay/game/versions/{minecraftVersion}/client.jar`
— a true Loom-convention sibling of `genPatchedGameSources`'s
`client-sources.jar` at the same path. Same-directory sibling pair
means "Choose Sources..." in the IDE attaches the right sources to
the compile JAR with no path navigation.

#### 5.19.2. Edit table

Same scope as SPEC §5.18.2's source patcher — bytecode-level instead
of text-level. {@code GameJarPatcher} (ASM-based, one
{@code ClassReader} → {@code ClassWriter} pass per modified class,
constant-pool sharing so method bodies copy at the byte level):

| Source format | Bytecode edit |
|---|---|
| `@InjectedInterface` target | Add interface FQN(s) to the class's `interfaces[]`. Slashed names. Dedupes against existing entries. |
| `accessible class` | Strip `ACC_PRIVATE` / `ACC_PROTECTED` on class header, set `ACC_PUBLIC`. |
| `accessible field` | Same on the field's access flags (name + descriptor match). |
| `accessible method` | Same on the method's access flags (name + descriptor match — overloads dispatch correctly). |
| `extendable class` | Strip `ACC_FINAL` from class header. |
| `extendable method` | Strip `ACC_FINAL` from the method's access flags. |
| `mutable field` | Strip `ACC_FINAL` from the field's access flags. |
| `inject-interface` | Same shape as `@InjectedInterface`. |
| `extend-enum` | **Skipped**. Adding an enum constant at bytecode level requires rewriting the static initializer (synthetic constructor call) + `$VALUES` array allocation + a new `public static final` field. The runtime loader handles enum extension at class load; consumer code referencing the new constant at compile time has to fall back to reflection until a future revision adds the rewriter. |

All edits are signature-level. The patcher never rewrites method
bodies — the compile-time JAR is read by the Java compiler for type
info, not executed, and runtime call-site adjustment (private → public
method dispatch switching from `INVOKESPECIAL` to `INVOKEVIRTUAL`) is
the loader's job on the unpatched runtime JAR. Skipping bodies keeps
the patcher's cost proportional to "classes that actually got
modified" rather than "every class in the JAR."

#### 5.19.3. Per-config classpath split

`GameArtifactConfigurator` (SPEC §5.15) creates the `minecraft`
configuration with Mojang-declared libraries ONLY — no client JAR.
The client JAR is wired per-configuration:

| Configuration | Client JAR | Source |
|---|---|---|
| `compileOnly` | Patched (`patchGameJarForInjection` output) | `PatchGameJarConfigurator`'s direct add to compileOnly. |
| `runtimeOnly` | Raw (`fetchGameJars` output) | `GameArtifactConfigurator`'s direct add to runtimeOnly. |

Both configurations also extend from `minecraft` and pick up libraries
that way. The split sidesteps two failure modes that would surface if
the patched JAR were on the runtime classpath too: idempotency drift
from re-applying access wideners against already-widened bytecode, and
duplicate-entry insertion in `interfaces[]` from the loader adding an
interface that's already there.

Java compiler reads class signatures from `compileOnly` for type
checking. The runtime loader transforms `runtimeOnly`'s raw bytecode
at class load. Two views of the same class — one for `javac`, one
for the JVM — kept consistent by their shared source-of-truth
(`@InjectedInterface` declarations + the consumer's `.classtweaker`).

#### 5.19.4. Always-on, low-overhead empty-plan case

The task is always registered. A consumer with no
`@InjectedInterface` declarations and no `.classtweaker` source emits
a byte-equivalent copy of the input JAR — same input bytes, same
output bytes. Gradle's task-output cache covers the no-op case
cleanly (the next build is up-to-date after one run). Runtime cost
for the patch step itself is bounded by Mojang JAR size, not patcher
complexity.

#### 5.19.5. Cache invalidation

`@InputFile` / `@InputFiles` declarations cover the normal invalidation
paths:

- Raw client JAR changes (e.g., `fetchGameJars` reruns on a new
  Mojang version) → patch reruns.
- A new `@InjectedInterface` / `@Mixin` declaration appears in
  consumer sources → patch reruns.
- The consumer's `.classtweaker` is edited → patch reruns.

Library `.classtweaker` source files (from bundled libraries on the
{@code libBundle} configuration) are NOT currently merged into the
plan — the patcher's scope is consumer-only. The runtime loader still
applies library tweakers via the merged `.classtweaker` /
`accesstransformer.cfg` that SPEC §5.17.5 emits. A follow-up may add
library-tweaker merge to the bytecode patch plan if a consumer needs
compile-time visibility into library-declared widening.

### 5.20. Loader patches (NeoForge / Forge)

NeoForge and Forge dev runs require a *patched* Minecraft JAR — the
vanilla Mojang JAR isn't enough. Both loaders publish:

* An official **installer jar** (`<launcher-coord>:installer@jar`)
  that, given a target directory, downloads vanilla MC + the
  loader's libraries + applies the loader's binary patches +
  writes a Mojang-launcher-shaped install tree on disk.
* A **userdev jar** (`<launcher-coord>:userdev@jar`) that carries
  the loader's source patches as unified diffs + access transformer
  configs — the IDE source-attach corpus.

Allay consumes both. The installer output backs the **compile +
runtime** classpath end-to-end. The userdev source patches feed the
**IDE source-attach** chain that decompiles vanilla MC + reshapes
the result to match what the loader actually loads.

#### 5.20.1. Pipeline overview

```
Production install                                 IDE source-attach
─────────────────                                  ─────────────────
installProductionLoaderClient                      genGameSources (Vineflower)
        │ (invokes the loader's official                  │
        │  installer headlessly)                          ▼
        ▼                                          extractNeoFormPatches
<gradleUserHome>/caches/allay/loader-install/      applyNeoFormPatches
  <loader>/<loaderVer>-mc<mcVer>/                  extractLoaderAccessTransformers
        │                                          applyLoaderAccessTransformers (JST)
        ▼                                          extractLoaderPatches
parseLaunchProfile                                 applyLoaderPatches
  (reads <install>/versions/<id>/<id>.json                │
   + inheritsFrom chain, rule-resolves                    ▼
   the OS-gated entries)                          patched-MC source tree
        │                                         (IDE-only — informs go-to-definition;
        ▼                                          not load-bearing for runtime)
launch-classpath.txt + launch-profile.json
        │
        ├─→ compile classpath (compileOnly + runtimeOnly)
        └─→ runClient / runServer (JavaExec from manifest)
```

The two paths are independent. Production install backs what
*executes*; the IDE source-attach pipeline backs what the maintainer
*reads*.

#### 5.20.2. IDE source-attach pipeline

Per loader subproject; only registered for NeoForge and Forge
(Fabric ships raw Mojang sources at runtime, no decompile work
needed).

1. **Decompile the merged MC jar.** `mergeMinecraftJars` (§5.15)
   produces a client+server joined jar with a dist-manifest
   sidecar. `genGameSources` (§5.18) decompiles it via Vineflower
   with the `vineflower-plugins` SPI pack on the classpath. The
   `unfinal-params` plugin strips `final` from method parameters;
   the `add-onlyin` plugin attributes `@OnlyIn(Dist.CLIENT/SERVER)`
   annotations from the dist-manifest. The Vineflower flag set
   mirrors NeoForm 26.1.2-1's `config.json` `decompile` function
   verbatim — matching bit-for-bit keeps downstream patch apply
   rates high.
2. **Extract + apply NeoForm normalization patches.** NeoForge
   userdev's `config.json` declares its NeoForm baseline as
   `mcp: net.neoforged:neoform:<version>@zip`; Forge's userdev
   declares `mcp: de.oceanlabs.mcp:mcp_config:<version>@zip`. Both
   zips ship a `patches/**` tree of normalization patches that
   reshape Vineflower's output to the baseline the loader's own
   patches were generated against (modifier rewrites, formatting
   normalizations). Allay reads the `mcp` coord from the resolved
   userdev's `config.json`, fetches the zip, extracts the patches,
   and applies them.
3. **Extract + apply loader source-level access transformers.**
   NeoForge and Forge userdev ship `ats/*.cfg` access-transformer
   files in NeoGradle's standard format. Allay extracts them and
   feeds them to NeoForge's JST CLI tool
   (`net.neoforged.jst:jst-cli-bundle`) via
   `--enable-accesstransformers --access-transformer=<file>` per
   `.cfg`, `--libraries-list=<file>` for type resolution. The
   output tree has visibility / final modifiers rewritten per the
   AT directives, matching what the loader's own userdev patches
   were generated against.
4. **Extract + apply loader's own userdev source patches.** The
   `patches/**/*.java.patch` tree inside the loader's userdev jar.
   Applied via Allay's in-house unified-diff applier
   (`me.roundaround.allay.loaderpatch.UnifiedDiffApplier`) which
   handles both Forge's standard hunk-header format and NeoForge's
   `+_,d` placeholder dialect. The applier tracks both patch-impact
   drift (delta from prior hunks' `newCount − oldCount`) and
   baseline-divergence drift (offset between the patch's declared
   coordinates and where matching content actually lives) so late
   hunks resolve correctly against per-file drift the fuzz matcher
   absorbs in earlier hunks.

The combined output is a per-loader patched `.java` tree under
`<gradleUserHome>/caches/allay/loader/<loaderId>/<loaderVer>-mc<mcVer>/patched-src/`.
The IDE attaches this tree as source for the production install's
patched MC jar, so a consumer stepping into `Minecraft.<init>` sees
NeoForge's `ClientModLoader.begin(...)` hook, the AT-modified
`boolean isDown` field, etc.

**Apply contract.** Source patches are best-effort:
`-Pallay.loaderpatch.continueOnError=true` logs + skips failing
hunks instead of aborting. Hunk failures don't break dev launches
(runtime doesn't depend on this pipeline) — they only degrade IDE
source quality (a few MC classes whose source view falls back to
unpatched Vineflower output).

#### 5.20.3. Production-install runtime pipeline

Per loader subproject; only registered for NeoForge and Forge
(Fabric has no installer step — its launcher coord is the runtime).

1. **Headless install.** `installProductionLoaderClient` resolves
   the loader's `<launcher-coord>:installer@jar`, pre-seeds an
   empty `launcher_profiles.json` stub in the cache dir (both
   installers reject the cache as "not a Minecraft launcher dir"
   without it), and invokes the installer's
   `net.minecraftforge.installer.SimpleInstaller` main class with
   `--install-client <cache-dir>` + `-Djava.awt.headless=true`.
   The installer downloads vanilla MC, the loader's universal +
   library JARs, applies its binary patches, and writes a
   Mojang-launcher-shaped tree:

   ```
   <gradleUserHome>/caches/allay/loader-install/<loader>/<loaderVer>-mc<mcVer>/
     launcher_profiles.json
     versions/<inheritsFromId>/<inheritsFromId>.jar    # vanilla MC
     versions/<inheritsFromId>/<inheritsFromId>.json
     versions/<launchProfileId>/<launchProfileId>.json # loader launch profile
     libraries/<group>/<artifact>/<ver>/...            # loader + transitive deps
     allay-install.log                                  # installer stdout/stderr
     .allay-install-complete                            # success marker
   ```

   Both loaders share the same `SimpleInstaller` Main-Class (fork
   lineage), so the invocation is identical across NeoForge and
   Forge — Allay reads the Main-Class from the resolved jar's
   `MANIFEST.MF` rather than hardcoding either.

2. **Parse the launch profile.** `parseLaunchProfile` reads
   `<install>/versions/<launchProfileId>/<launchProfileId>.json`
   and walks its `inheritsFrom` chain (loader profile → vanilla
   profile), merging libraries (loader's `group:artifact[:classifier]`
   coord wins on conflicts), appending JVM + game args, and
   rule-resolving OS-gated entries against the current host.
   Output: two cache files under
   `<projectDir>/.gradle/allay/install/`:

   * `launch-profile.json` — full manifest (mainClass, jvmArgs,
     gameArgs, classpath jar list, vanilla MC jar path) consumed
     by `runClient` / `runServer` launch wiring.
   * `launch-classpath.txt` — one absolute jar path per line, fed
     to the consumer's `compileOnly` + `runtimeOnly` via a Gradle
     file collection.

3. **Compile classpath.** `GameArtifactConfigurator` puts the
   launch classpath jars on both `compileOnly` and `runtimeOnly`
   for NeoForge / Forge. AL-015's `patchGameJarForInjection`
   (§5.19) layers consumer `@InjectedInterface` declarations +
   class-tweaker directives on top of the install's patched MC
   for the compile side only — its input rewires from the raw
   Mojang client jar to the install's
   `libraries/net/neoforged/minecraft-client-patched/<ver>/...jar`
   (NeoForge) or
   `libraries/net/minecraftforge/forge/<launcherCoord>/forge-<launcherCoord>-client.jar`
   (Forge) per the convention each installer follows.

4. **Runtime launch.** `runClient` / `runServer` build their
   `JavaExec` configuration from the parsed manifest at task
   execution time (`LaunchProfileArgs`). The mainClass is the
   loader's production launcher class (e.g.
   `net.neoforged.fml.startup.Client` for NeoForge,
   `net.minecraftforge.bootstrap.ForgeBootstrap` for Forge), JVM
   args + game args carry Mojang launcher template variables
   (`${library_directory}`, `${game_directory}`, `${assets_root}`,
   `${assets_index_name}`, `${auth_*}`, etc.) that
   `LaunchProfileArgs` substitutes against the run-config-resolved
   paths + placeholder identity (or real credentials for
   `runClientAuthenticated`).

#### 5.20.4. Caching

| Cache root | Owner | Lifetime |
|---|---|---|
| `<gradleUserHome>/caches/allay/loader-install/<loader>/<loaderVer>-mc<mcVer>/` | `installProductionLoaderClient` | One install per `(loader, loaderVer, mcVer)` triple; shared across consumer projects. |
| `<gradleUserHome>/caches/allay/loader/<loader>/<loaderVer>-mc<mcVer>/patched-src/` | IDE source-attach chain (§5.20.2) | Per-triple; shared. |
| `<projectDir>/.gradle/allay/install/launch-profile.json` + `launch-classpath.txt` | `parseLaunchProfile` | Per consumer; recomputed when the install dir changes. |
| `<projectDir>/.gradle/allay/game/versions/<mcVer>/client.jar` | `patchGameJarForInjection` (§5.19) | Per consumer; recomputed when consumer `@InjectedInterface` declarations or class-tweaker source change. |

#### 5.20.5. Versioning + drift

Patches and installer artifacts are pinned to a specific loader
version (`loader_version` in `gradle.properties`) plus, for Forge,
a separate `loader_mc_segment` when the loader's published coord
embeds an MC segment that differs from `minecraft_version` (Forge's
`26.1-62.0.9` style: MC segment `26.1`, loader version `62.0.9`,
actual MC bytecode pinned via `minecraft_version=26.1.2`). Bumping
either version invalidates the install cache and triggers a fresh
headless install. The source-patch apply rate is observable via the
`continueOnError` log; the binary-patch apply happens inside the
official installer and is opaque to Allay (any apply failure fails
the install task with the installer's own log pointer).

### 5.21. Data generation

Allay drives Minecraft's vanilla data generation through a single
**loader-neutral** task, `runData`. Data generators emit loader-agnostic
assets — recipes, loot tables, tags, advancements, block/item models,
lang — so the pipeline neither needs nor wants any loader runtime or launch
profile on its classpath. The whole feature is `net.minecraft.data` plus the
consumer's own provider classes; the loaders never enter the picture.

#### 5.21.1. Provider discovery

Data-generation providers are plain classes marked with the plugin's `@DataGen`
annotation (§7.4). The `processAnnotations` bytecode scan (§5.6) records every
`@DataGen` class FQN into `ScanResult#datagenProviders` (in scan order) and
writes it to the annotation-scan JSON. That field is *only* consumed by
`runData`; it is never written into a loader manifest. Each provider must have a
public no-arg constructor and implement
`me.roundaround.trove.datagen.AllayDataGenerator`.

#### 5.21.2. The `runData` task

`runData` is a plain `JavaExec` (group `allay datagen`) whose main class is
trove-datagen's `me.roundaround.trove.datagen.DatagenLauncher` — a thin
launcher over `net.minecraft.data`. Its classpath is assembled from, and
*only* from:

- the **raw** Mojang client JAR from the root `fetchGameJars` task (no loader
  patches applied — this is the unpatched vanilla bytecode);
- the Mojang-declared libraries from the root `resolveGameLibraries` task
  (every `**/*.jar` under the resolved libraries dir);
- the consumer's own `main` source-set output (compiled classes + processed
  resources — where vanilla finds existing data and the provider classes
  themselves);
- the **unrelocated** `libBundle` JARs (which carry trove-datagen and the
  launcher itself).

There is deliberately **no** loader install, **no** launch profile, and **no**
loader runtime on the classpath. The launcher receives three program args:

| Arg | Value |
|---|---|
| `--output` | the configured generated-output dir (§5.21.3), absolute path |
| `--mod-id` | the project's `mod_id` |
| `--providers` | comma-joined list of the scanned `@DataGen` provider FQNs (empty string when there are none — the launcher tolerates it) |

The launcher constructs each provider by its no-arg constructor and runs it
through vanilla's `DataGenerator`.

#### 5.21.3. Output

Generated assets are written to `outputDir` (default `{projectDir}/src/main/generated`,
configurable via the `datagen { outputDir }` DSL — §4.4.1). This directory is
**committed to source control** and is wired in as a `main` resources `srcDir`,
so the generated assets are folded into the mod's resources and packaged into
the JAR like any other hand-authored resource. (Gradle tolerates a missing or
empty `srcDir`, so an un-run datagen project still builds.)

#### 5.21.4. Helper API placement

The consumer-facing data-generation surface — `AllayDataGenerator` and the
Fabric-style provider helpers — lives in the **trove-datagen** library, bundled
via `libBundle`, **not** in Allay's `api` JAR. Allay's `api` JAR stays
game-free by design (it contains only the build-time marker annotations); the
provider helpers necessarily reference `net.minecraft.data`, so they belong in
a game-classpath library, not in the plugin's compile-only API.

#### 5.21.5. Configuration-cache safety

Nothing about `runData` resolves at configuration time. The classpath is wired
through lazy `Provider`s, and the program args are supplied by a `Serializable`
`CommandLineArgumentProvider` (`DatagenArgsProvider`) that reads the scan JSON
at task-execution time, so the provider list always reflects the latest compile.
The run directory (`{projectDir}/run/`) is created in a `doFirst`. The
`processAnnotations` wiring + `dependsOn` are deferred to `afterEvaluate`
because `AnnotationsConfigurator` registers that task later in the configurator
list; the same `afterEvaluate` disables `runData` when `datagen.enabled` is
false.

---

### 5.22. Game testing

Allay drives two complementary automated-test paths against the modded game, both
discovered through the build-time bytecode scan (§5.6) and both reusing the existing
run-launch machinery (§5.16) rather than re-implementing classpath assembly:

- **`runClientGameTests`** — an end-to-end **client** test. Launches the real modded
  Minecraft client (a genuine window / OpenGL context), creates a throwaway world,
  and drives it (look, move, mine, fly, click UI) before asserting in-game state.
  Covers behaviour that needs a player, a `Screen`, or a key binding.
- **`runServerGameTests`** — a headless **server** test path built on vanilla's
  `GameTestServer` for the much larger set of server-side behaviour that needs no
  window.

#### 5.22.1. Discovery annotations

Two `@Retention(CLASS)` markers in Allay's API jar (package
`me.roundaround.allay.api.gametest`), scanned exactly like `@DataGen` (§5.6) and
stripped from any shipped JAR by `ApiAnnotationStripper`:

- `@ClientGameTest` — on a TYPE. Recorded in `ScanResult#clientGameTests`. The class
  must have a public no-arg constructor and implement trove-gametest's
  `ClientGameTest` runtime interface (its `runTest(ClientTestContext)` receives the
  driver).
- `@ServerGameTest` — on a TYPE. Recorded in `ScanResult#serverGameTests`. Marks a
  holder of methods carrying vanilla's method-level
  `net.minecraft.gametest.framework.GameTest` (named distinctly to avoid a clash in
  consumer imports). Registered with the vanilla `GameTestRegistry` at launch.

Neither is ever written to a mod manifest. The FQNs reach the launchers by
`Class.forName`, never by runtime reflection on the annotation — identical to the
`@DataGen` → `runData` contract.

Two further `@Retention(CLASS)` markers in the same `gametest` package, scanned and
stripped the same way, narrow *which* discovered tests actually run (see §5.22.6):

- `@Only` — on a game-test TYPE. Focuses the run: when any `@Only` is present on a
  side, only the focused tests on that side run. Recorded in
  `ScanResult#onlyGameTests`.
- `@Disabled` — on a game-test TYPE. Skips that test. Recorded in
  `ScanResult#disabledGameTests`. Wins over `@Only` on the same class.

#### 5.22.2. The `gametest` source set

When `gametest.createSourceSet` is true (default), Allay creates a `gametest` source
set whose compile classpath extends the main source set's output + compile classpath
(so tests see the consumer's mod classes, the Allay-provided Minecraft classpath, and
the `libBundle` libraries) and a `gametestImplementation` / `gametestRuntimeOnly`
configuration pair chained off `implementation` / `runtimeOnly`. For multi-loader
consumers a shared `{commonSourcesDir}/src/gametest/java` tree is folded in, the
loader-neutral analog of §-common-sources for `main`. The test framework
(the per-loader `trove-{loader}-gametest`, AL-051) is declared on
`gametestImplementation` — **never** `libBundle` — so it is never shaded into the
*shipped* mod jar; it is instead shaded into a separate, test-only jar (§5.22.5).

The gametest source set's compiled output is fed into `processAnnotations` (so the
test FQNs land in `out.json`). At run time the test classes reach the game inside
the relocated `gametestShadowJar` (§5.22.5), not loose on the classpath. Test
classes must carry **no** `@Mixin` / `@Entrypoint` (those would leak into a
manifest) — they are plain classes loaded by FQN, and they live in the consumer's
own package so relocation never touches them (their scanned FQNs stay valid).

#### 5.22.3. The two tasks

Both are the **identical** `JavaExec` launch as `runClient` / `runServer` (same
classpath, same loader launch profile, mod loaded) registered by
`RunConfigConfigurator`; `GameTestConfigurator` only layers the test concern on in
`afterEvaluate`: re-groups them under `allay test`, stages the relocated
`gametestShadowJar` into `run/mods/` alongside the consumer's mod jar (§5.22.5),
depends on `processAnnotations`, and contributes a `Serializable`
`CommandLineArgumentProvider` that reads `out.json` at task time and emits the
`-Dtrove.gametest.*` system-property contract:

| Property | Meaning |
|---|---|
| `trove.gametest.run=true` | tells the trove-gametest runtime to take over startup |
| `trove.gametest.mode=client\|server` | which path |
| `trove.gametest.tests=<csv FQNs>` | the discovered `@ClientGameTest` / `@ServerGameTest` classes |
| `trove.gametest.report=<dir>` | JUnit-XML report output (`run/test-results/{clientGameTests,serverGameTests}`) |
| `trove.gametest.username`, `trove.gametest.timeout` | from the DSL |
| `trove.gametest.exitWhenDone=true` | the runtime halts with `pass?0:1` so a red test fails the Gradle build |

`runServerGameTests` lets that non-zero exit fail the build directly (JavaExec's
default). `runClientGameTests` instead runs with `ignoreExitValue` set: a `doLast`
parses the JUnit-XML the run wrote, logs an **end-of-run overview** (every test, its
PASS/FAIL status + duration, failures annotated with their message, then a totals
line), and only then re-derives the build's pass/fail from the report + the captured
exit code — so the overview is the last thing the task prints rather than being
pre-empted by the failing exit. The report dir is cleared before each run, so a
launch/crash that produces no report is reported as exactly that (not a stale pass).

Each half is disabled (task stays registered, `enabled=false`) when its slice of the
DSL is off.

#### 5.22.4. DSL

```
allay {
  gametest {
    enabled = true            // master toggle (both tasks)
    enableClientTests = true  // gates runClientGameTests
    enableServerTests = true  // gates runServerGameTests
    createSourceSet = true    // create the `gametest` source set
    eula = false              // acknowledge the EULA for throwaway client-test worlds
    username = "Player0"
    timeoutSeconds = 300
  }
}
```

Field set echoes Fabric Loom's `GameTestSettings`. Under an umbrella the block is
inherited by per-loader subprojects via the usual `inheritFrom` convention.

#### 5.22.5. Runtime counterpart + the relocated test jar (AL-051)

The in-game driver/utility API and the test runners live in the `trove-gametest`
module (the client `ClientTestContext` + world/look/move/mine/fly/UI helpers, and the
`ServerTestLauncher` over `GameTestServer`). Under **Option B (uniform shaded)** the
consumer + its bundled Trove run **relocated** on every loader (§5.16: all loaders
stage the mod jar into `run/mods/`), so the harness can no longer be reached by a
reflective hop from trove-core into an unrelocated launcher. Instead:

- **trove-gametest is a per-loader, self-starting test mod** (Trove TR-026). The
  loader-neutral runner classes are shared via `modules/gametest/common/`; each
  `trove-{loader}-gametest` carries a manifest (`fabric.mod.json` /
  `neoforge.mods.toml` / `mods.toml`, modId `trovegametest`) + a thin entrypoint
  (Fabric `ModInitializer`; NeoForge/Forge `@Mod`) that calls
  `GameTestLauncher.bootstrap()` at mod construction. `bootstrap()` self-guards on
  `-Dtrove.gametest.run` and is idempotent, so the mod is inert on a plain
  `runClient`. The old reflective `GameTestBootstrap` (trove-common) is deleted.

- **Allay builds a `gametestShadowJar`** (`GameTestConfigurator`): a Shadow jar of the
  gametest source set + a narrow internal config holding only the consumer's
  *directly*-declared gametest deps (`trove-{loader}-gametest`, not the inherited
  `implementation` / `libBundle` — so trove-common is **not** re-bundled; a second
  relocated copy would split `ClientLifecycle`'s static dispatch state). It relocates
  trove into the consumer namespace with the **same** `relocatedPrefix`
  (`<groupId>.<modId>.<libShortName>`) the shipped jar uses, and rewrites the loader
  manifest's entrypoint FQN. Staged into the same `run/mods/` as the consumer jar, it
  is discovered as its own `trovegametest` mod and resolves against the consumer's
  relocated trove-core / trove-common. The consumer's own `@*GameTest` classes are in
  the consumer package, so relocation leaves them (and their scanned FQNs) untouched.

This makes the game-test path uniform across all three loaders (fixing the
Forge-specific breakage and its NeoForge/Fabric generalization under Option B). The
end-to-end runtime matrix (real dev launch × 3 loaders) is a display-host /
maintainer step.

#### 5.22.6. Selecting which tests run

Client tests launch a real window and run sequentially, so a full suite is slow.
Two complementary mechanisms narrow a run; both resolve **entirely build-side** in
`GameTestConfigurator` (the `GameTestJvmArgs` provider applies them when it builds
the `trove.gametest.tests` CSV), so trove-gametest's runtime is unchanged — it just
receives the already-filtered FQN list.

- **In-source markers `@Only` / `@Disabled`** (§5.22.1) — the build-time analog of
  Jasmine's `it.only` / `xit`. Sticky and reviewable in diffs; good for parking a
  flaky test (`@Disabled`) or focusing while iterating (`@Only`). Resolution per side
  (the two tasks are independent): drop every `@Disabled`, then — if any `@Only`
  exists on that side — restrict to those. `@Disabled` wins over `@Only` on the same
  class. An `@Only` on the *other* side does not affect this side.

- **Ad-hoc `-Pallay.gametest.tests=<patterns>`** — comma-separated; each pattern
  matches a discovered test by full FQN, simple class name, or a `*` / `?` glob
  against either (case-sensitive). Read via `gradleProperty` (a tracked,
  config-cache-fingerprinted input, like `allay.loaderpatch.continueOnError`).
  Switching which test runs needs no source edit (and no recompile of the test
  sources). Example: `./gradlew runClientGameTests -Pallay.gametest.tests=FireTest`.

**Precedence:** an explicit `-P` filter **wins** and ignores the markers entirely —
so you can force-run even an `@Disabled` test by naming it. With no `-P` filter the
markers apply. A `-P` filter that matches nothing logs a warning (listing the
available simple names) and runs zero tests; the markers resolving to zero, or no
selection at all, both still launch (a zero-test run trivially passes). Each task
logs the resolved set (and the reason) just before the launch.

---

## 6. Custom Tasks

All tasks below are registered by default. Tasks marked "skipped if disabled" are not
registered when the corresponding feature flag is off; otherwise they exist but may
no-op.

> **Note on remap tasks.** Because the plugin targets Minecraft 26.1+, there is **no**
> `remapJar`, `remapSourcesJar`, or any equivalent name-translation task in the
> registered task set. Do not depend on or wire to these tasks; they do not exist.
> The standard `jar` (or `shadowJar`, when bundling the library) is the canonical
> published binary. There IS a Vineflower-backed decompile task — `genGameSources`
> (§5.18) — but its job is sources-for-IDE only; it never participates in
> compilation, mapping, or publishing.

A `—` in the Group column means the task has no group set, so it falls into the IDE's "other tasks" bucket and is omitted from the default `gradle tasks` listing — see §2 for the rationale.

| Name | Group | Type | Description |
|---|---|---|---|
| `generateConstants` | — | DefaultTask | Writes the generated `Constants.java` into `{buildDir}/generated/sources/java/`. Wired into `compileJava` via `srcDir(taskProvider)`. Skipped when constants generation is disabled. |
| `generateBundleInfo` | — | DefaultTask | Writes one `{libPackagePrefix}.gen.BundleInfo` per bundled library (derived from `libBundle`'s resolved artifacts at execution time) into `{buildDir}/generated/sources/java/bundle-info/`. Always registered; emits nothing when `libBundle` is empty. |
| `fetchVersionManifest` | — | DefaultTask | Downloads Mojang's `version_manifest_v2.json` to `{cache}/game/`. ETag-cached. |
| `fetchVersionMetadata` | — | DefaultTask | Downloads the per-version metadata JSON for `minecraft_version`. SHA-1 verified. |
| `fetchGameJars` | — | DefaultTask | Downloads client and server JARs from Mojang's CDN. SHA-1 verified. Populates the `minecraft` configuration. |
| `resolveGameLibraries` | — | DefaultTask | Adds Mojang-declared library dependencies to the `runtimeOnly` configuration, filtered for the running platform. |
| `fetchAssetIndex` | — | DefaultTask | Downloads the asset index JSON. |
| `fetchAssets` | — | DefaultTask | Downloads asset objects in parallel via the worker API; verifies hashes; lays them out in Mojang-conventional structure. |
| `extractNatives` | — | DefaultTask | Extracts platform-specific native libraries into `{cache}/game/natives/{version}/{platform}/`. |
| `generateRunConfigs` | `allay setup` | DefaultTask | Writes IDE run configurations (IntelliJ XML, Eclipse `.launch`, VS Code `launch.json` entries) and ensures the `runClient`/`runServer` `JavaExec` tasks are configured. |
| `runClient` | `allay run` | JavaExec | Launches the loader's client entry point with the configured classpath, JVM args, and program args. |
| `runServer` | `allay run` | JavaExec | Launches the loader's server entry point. |
| `runClientNoMod` | `allay run` | JavaExec | Same as `runClient` but with the consumer's source-set output (containing the FMJ / `@Mod` class) omitted from the classpath. Useful for A/B "is this the mod's fault?" repros and for verifying config-screen / KeyMapping registration behavior survives without the consumer mod. Skips the `assemble` dependency since no consumer JAR is needed. |
| `runServerNoMod` | `allay run` | JavaExec | Server-side sibling of `runClientNoMod`. |
| `runData` | `allay datagen` | JavaExec | Runs vanilla data generation (loader-neutral) for every `@DataGen` provider via trove-datagen's `DatagenLauncher` (§5.21). Classpath is the raw client JAR + Mojang libs + consumer classes + unrelocated `libBundle`; no loader or launch profile. Depends on `compileJava`, `processAnnotations`, and the root `fetchGameJars` / `resolveGameLibraries`. Disabled (stays registered, no-ops) when `datagen.enabled` is false. |
| `runClientGameTests` | `allay test` | JavaExec | End-to-end client test: the `runClient` launch plus the `-Dtrove.gametest.*` system properties (§5.22) that tell trove-gametest to run every `@ClientGameTest` in a real window. The test set is narrowed by `@Only` / `@Disabled` and the `-Pallay.gametest.tests` filter (§5.22.6). Runs with `ignoreExitValue`; a `doLast` parses the JUnit-XML report (`run/test-results/clientGameTests`), logs a per-test PASS/FAIL overview + totals, then fails the build itself if any test failed (or the run crashed before reporting) — so the overview is the last thing printed. Stages the relocated `gametestShadowJar` (§5.22.5) into `run/mods/`; depends on `processAnnotations` + `gametestShadowJar`. Disabled when `gametest.enabled` / `gametest.enableClientTests` is false. |
| `runServerGameTests` | `allay test` | JavaExec | Headless server test: the `runServer` launch plus the same system-property contract for every `@ServerGameTest`, run via vanilla `GameTestServer` (§5.22). Same `@Only` / `@Disabled` / `-Pallay.gametest.tests` selection as `runClientGameTests` (§5.22.6). Disabled when `gametest.enabled` / `gametest.enableServerTests` is false. |
| `processAnnotations` | — | DefaultTask | Scans compiled classes (project + targeted game classes + bundled library JARs) for plugin and loader annotations, writes structured findings to `build/allay/annotations/out.json`. Depends on `compileJava`. Skipped if all annotation features disabled. |
| `updateInterfaceInjections` | `allay setup` | DefaultTask | Scans source files for `@InjectedInterface`/`@Mixin` and writes `loom:injected_interfaces` into the source `fabric.mod.json`. Invalidates the patched-game-JAR cache afterwards. Skipped if injected-interface feature disabled. |
| `genGameSources` | — | DefaultTask | Decompiles the Mojang client JAR via Vineflower to `{gameCache}/sources/{version}/client.jar` (AL-011). Hoisted onto the root project; output is shared across every Allay-using project on the machine. Depends on `fetchGameJars` + `resolveGameLibraries`. |
| `genPatchedGameSources` | — | DefaultTask | Takes the raw sources from `genGameSources` and rewrites the entries that match this project's `@InjectedInterface` declarations and `.classtweaker` directives, producing `{projectDir}/.gradle/allay/game/versions/{version}/client-sources.jar` (AL-012). Filename mirrors Loom's `<jarbase>-sources.jar` convention; co-locates with `patchGameJarForInjection`'s `client.jar` as a single-directory sibling pair. Per-project — the patch plan derives from this project's own source tree. |
| `patchGameJarForInjection` | — | DefaultTask | Applies the consumer's `@InjectedInterface` declarations + `.classtweaker` directives to the raw Mojang client JAR's bytecode via ASM (signature-level edits: interface injection, visibility widening, final stripping). Output is `{projectDir}/.gradle/allay/game/versions/{version}/client.jar` (AL-015). Wired onto `compileOnly` so consumer code compiles against the modified contracts; `runtimeOnly` keeps the raw JAR and the loader applies its own class-load-time transforms there. |
| `populateModResources` | — | DefaultTask | Reads `processAnnotations` output, merges lang files, regenerates the mod manifest and per-package mixin configs, writes everything under `build/allay/resources/`. Disabled in library mode. Depends on `processAnnotations` when annotations are enabled. |
| `prepareDevWorld` | `allay setup` | DefaultTask | Initializes `options.txt` and `eula.txt` in the dev working directory. |
| `cleanGameArtifacts` | `allay cleanup` | Delete | Deletes Allay's per-Gradle-user-home game cache (manifests, version metadata, game JARs, libraries, asset objects, natives). |
| `cleanAllayCache` | `allay cleanup` | Delete | Deletes Allay's per-project cache directory. |
| `deleteCachedPlugin` | `allay cleanup` | Delete | Deletes Allay's own artifacts from Gradle's global module cache (`{gradle-home}/caches/modules-2/files-2.1/me.roundaround/allay` and the library group). |
| `publishRelease` | `allay publishing` | DefaultTask | Convenience alias for `publishMavenPublicationTo{selfHostedMavenName}Repository`. Registered only when `selfHostedMavenUrl` is set. |
| `publishLocal` | `allay publishing` | DefaultTask | Convenience alias for `publishMavenPublicationToMavenLocal`. |
| `openMavenLocalRepo` | `allay publishing` | OpenLocalMavenRepoTask | Opens the consumer's Maven Local directory in the OS's file explorer. |
| `publishToModrinth` | `allay publishing` | DefaultTask | Uploads the current build's primary JAR (and the optional sources jar) to Modrinth as a new version (§5.14, workflow 1). Depends on `assemble`. Skipped when `modrinth.projectId` is unset; fails with a clear message when set but `modrinth_token` is missing. |
| `publishToCurseForge` | `allay publishing` | DefaultTask | Same as `publishToModrinth` but for CurseForge. Skipped/fails per the same rules. |
| `publishMod` | `allay publishing` | DefaultTask | Convenience: runs `publishToModrinth`, `publishToCurseForge`, and `updateDescription` for every configured platform. Depends on `assemble`. |
| `updateCompatibility` | `allay publishing` | DefaultTask | Updates an already-published version's game-version compatibility list on each in-scope platform (§5.14, workflow 2). Accepts `--add-version`, `--remove-version`, `--replace`, `--version`, and `--platform` command-line options. Does not depend on `assemble`. |
| `updateDescription` | `allay publishing` | DefaultTask | Refreshes each configured platform's project page body from `release.descriptionFile` (§5.14, workflow 3). Does not depend on `assemble`. |

The plugin also **reconfigures** these standard tasks:

| Name | Reconfiguration |
|---|---|
| `processResources` | Adds `populateModResources`'s output as an input source, with `INCLUDE` duplicates strategy. |
| `jar` | Includes the root `LICENSE` file as `LICENSE_{modId}`; sets `Allay-Plugin-Version` in the manifest. **Disabled** when the shaded JAR is active. |
| `shadowJar` | Disabled in library mode or when no library is bundled. Otherwise: bundles the literal `libBundle` configuration (AL-002); relocates `{libGroup}.{libId}` → `{groupId}.{modId}.{libId}`; rewrites resource paths `assets/{libId}/` → `assets/{modId}/`; excludes library lang files, library mixin configs, library FMJ, and the library's stub `BundleInfo.class`; rewrites text content of remaining mixin/FMJ resources to use the relocated package; merges service files; sets classifier `""`; includes consumer LICENSE; sets the manifest plugin-version attribute. |
| `assemble` | Depends on the shaded JAR when bundling is active. |
| `compileJava` | Depends on `generateConstants` and (when applicable) `generateBundleInfo` via lazy `srcDir` wiring. |
| `test` | Configured for JUnit Platform with working dir `run/`, when loader testing is enabled. |

---

## 7. Plugin-Defined API for Consumer Code

The plugin publishes an `api`-classifier JAR that consumer code compiles against. It
contains:

### 7.1. `@Entrypoint(value)`

Targets: `TYPE`, `METHOD`, `FIELD`. Retention: `CLASS`. The `value` string identifies
which entrypoint slot the element registers into. Standard string constants on the
annotation: `MAIN`, `CLIENT`, `SERVER`, `PRE_LAUNCH`, `MOD_MENU`. Custom strings are
permitted; unrecognized types are sorted alphabetically after the known set in the
output manifest.

### 7.2. `@MixinEnv(value)`

Targets: `TYPE`. Retention: `CLASS`. Overrides the auto-detected environment for a
mixin class. Enum values: `COMMON`, `CLIENT`, `SERVER`. Only relevant when applied
*alongside* the loader's own `@Mixin` annotation.

### 7.3. `@InjectedInterface`

Targets: `TYPE` (on interfaces). Retention: `CLASS`. Marks the interface as injectable.
The plugin pairs these with `@Mixin` classes that implement them to produce the
`loom:injected_interfaces` entries.

### 7.4. `@DataGen`

Targets: `TYPE`. Retention: `CLASS`. Marker annotation (no elements). Marks a class
as a data-generation provider. The plugin's bytecode scan records it (§5.6) and hands
the FQN to the loader-neutral `runData` launcher (§5.21); it is never emitted into any
loader manifest. The annotated class must have a public no-arg constructor and implement
`me.roundaround.trove.datagen.AllayDataGenerator` (provided by the trove-datagen library,
bundled via `libBundle` — not by Allay's `api` JAR, which stays game-free).

A re-implementation should keep these API artifacts ABI-stable across non-major releases
of the plugin so that mods compiled against an older plugin remain compatible.

---

## 8. Filesystem Conventions

| Location | Purpose |
|---|---|
| `{projectDir}/run/` | Default dev working directory (`prepareDevWorld`, `test`, `runClient`, `runServer`, `runData`). |
| `{projectDir}/src/main/generated` | Committed data-generation output (`runData`, §5.21). Configurable via `datagen { outputDir }`. Added to the `main` resources as a `srcDir` so generated assets are packaged. |
| `{projectDir}/LICENSE` | Bundled into the JAR as `LICENSE_{modId}`. |
| `{buildDir}/generated/sources/java/` | Output of `generateConstants` (`Constants.java`) and `generateBundleInfo` (one `BundleInfo.java` per bundled library, each in that library's namespace). Wired into the main source set via `srcDir(taskProvider)`. |
| `{buildDir}/allay/annotations/out.json` | Output of `processAnnotations`. JSON; the `.json` extension reflects the content (the spec previously suggested `out.txt`, but JSON-extension files are obviously parseable to humans opening them in editors). |
| `{buildDir}/allay/resources/` | Output of `populateModResources` (merged lang, generated manifest and mixin configs). |
| `{gameCache}/version_manifest_v2.json` | Mojang's version index. ETag-cached. |
| `{gameCache}/versions/{version}/` | Per-version metadata and game JARs (`version.json`, `client.jar`, `server.jar`). |
| `{gameCache}/assets/indexes/{indexId}.json` | Asset index JSON. |
| `{gameCache}/assets/objects/{2-char-prefix}/{full-hash}` | Asset object files. |
| `{gameCache}/natives/{version}/{platform}/` | Extracted native libraries. |
| `{cache}/release/published-versions.json` | Cache of published version/file IDs returned by Modrinth and CurseForge upload calls, keyed by `{platform}:{fullVersion}`. Read by compatibility-update and description-refresh workflows to avoid re-querying the platform. |
| `{buildDir}/release/curseforge-description.md` | Processed description markdown destined for CurseForge, written to disk only when the platform's API does not support programmatic updates (so the user can paste it manually). |

`{cache}` refers to Allay's per-project cache (`{projectDir}/.gradle/allay/` or
similar). `{gameCache}` refers to Allay's per-Gradle-user-home game-artifact cache
(`{gradleUserHome}/caches/allay/game/`). `{buildDir}` is the standard Gradle build
dir.

---

## 9. Manifest Attributes

Custom main-class manifest attributes set on built JARs:

| Attribute | Value |
|---|---|
| `Allay-Plugin-Version` | Allay's version. Set on `jar` and `shadowJar`. |

The loader may also expect attributes of its own (e.g. JAR-type metadata); the plugin
does not interfere with those.

---

## 10. Consumer Project Surface (Reference)

For a re-implementation targeting a different mod loader, the *consumer-visible* surface
that must be preserved is roughly:

- A consumer's `build.gradle.kts` with only `plugins { id("me.roundaround.allay") version "x" }`
  plus an `allay { … }` block (using only documented DSL).
- A consumer's `gradle.properties` with the documented property keys.
- Source code can `import` the plugin-defined annotations and the
  `generated.Constants` class.
- The set of named tasks listed in §6.

Every other internal, structural, or naming choice is implementation-detail and may be
re-shaped freely in a port.

---

## 11. Roadmap (informational)

These are the post-v1 items still open. Each is tracked under its own
`AL-NNN` ID in the workspace [`TASKS.md`](../claude-workdir/TASKS.md);
inline citations point at the ID so the lists stay in sync.

- **Richer dev-world setup** (`AL-026`). `prepareDevWorld` already
  emits `options.txt` (sound/music + view distance + render distance
  + max-fps + narrator — narrator-off default landed 2026-05-16) and
  `eula.txt`. Still open: world creation scripting, recipe-unlock
  pre-registration, configurable default-player permissions — each
  requires its own per-loader file emission story (level.dat /
  playerdata / advancements) well beyond the options.txt text-rewriter
  substrate. Schedule when a consumer asks.
- **Cross-loader source-tree integration** (`AL-027`). A single
  source tree that builds against multiple loaders without the
  multi-subproject layout (i.e. `common/` + per-loader `srcDir`
  pattern collapsed into one project). Pairs with the broader
  cross-loader mod-library integration story.
- **In-house TOML reader/writer** (`AL-029`) — landed. The TOML
  manifest writers (`TomlManifestPatcher`, `TomlSourceManifestUpdater`,
  and `LibraryMixinExtractor`'s TOML parse path) now use
  `me.roundaround.allay.util.toml.TomlDocument`, an order-preserving
  parser / writer scoped to the mod-manifest subset of TOML (all four
  string flavors, integers, booleans, inline scalar arrays, standard
  tables, array-of-tables, dotted keys / sections). The `night-config`
  dependency is gone from `libs.versions.toml` and
  `plugin/build.gradle.kts`. Trivia preservation is partial — original
  comments and indentation are dropped, but insertion order is preserved
  end-to-end, which is the property the predecessor failed at (writing a
  single field reformatted the whole file). Full comment-preserving
  round-trip is the remaining gap, deferred until a consumer asks.

