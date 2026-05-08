# Allay — Implementation Plan

This plan turns `SPEC.md` into a phased, dependency-ordered build-out. Each task references the spec section that defines it. A task is "done" only when its outputs match the spec and the configuration-cache rule (`SPEC.md` §"Architectural commitments") still holds.

Two rules apply to every phase:

- **No upstream mod-toolchain plugin.** Only stock Gradle + the shading plugin.
- **All work in tasks, no I/O at configuration time.** Every file read, JAR open, or download is a task with declared `@Input`/`@Output`s. CI runs with `--configuration-cache`.

Legend: `[ ]` not started · `[~]` in progress · `[x]` done.

### Loader matrix

Allay treats Fabric, NeoForge, and Forge as first-class loaders (Quilt is a stretch goal). One Allay-applied project = one loader; multi-loader mods are multi-subproject Gradle builds with one Allay subproject per loader (`fabric/`, `neoforge/`, `forge/`, plus an optional `common/` for shared code). The active loader is selected via the `loader` property (default `"fabric"`) and resolved against the `LoaderProfile` enum at apply time.

Each loader differs in: (a) Maven repo, (b) launcher artifact + main class, (c) mod-manifest format and filename, (d) interface-injection key, (e) which optional add-on properties (fabric_version / mod_menu_version / dev_login_version / qsl_version) actually apply. The `LoaderProfile` enum is the single dispatcher for these per-loader values; phases that touch any of them call into it rather than hardcoding a loader.

The `allay_disabled` property lets a subproject opt out of Allay entirely — the plugin applies `java-library` only and skips every other configurator. Use this when (e.g.) NeoForge hasn't been updated to match the parent project's `minecraft_version` yet and you want to keep the subproject in `settings.gradle.kts` (so the IDE sees it) without breaking builds of the loaders that *have* caught up.

Verification status as of this plan:
- **Fabric, NeoForge, Forge** — first-class. Every per-loader path (repo, launcher, manifest patching, source-manifest interface-injection writing, library bundling, run config main class + program args, JUnit testing harness) is implemented and dispatched via `LoaderProfile` with documented values.
- **Quilt** — stretch. `LoaderProfile.QUILT` carries documented values (Fabric-compatible launcher classes, the `quilt_loader.injected_interfaces` key, the `qsl_version` add-on hook), but no Quilt-only consumer has been driven through the suite yet.

---

## Phase 0 — Project bootstrap

Goal: a buildable, publishable empty Gradle plugin project.

- [x] Gradle wrapper (`gradlew`, `gradlew.bat`, `gradle/wrapper/`) pinned to a current Gradle version. (Gradle 9.2.0; produced by `gradle init`.)
- [x] Root `build.gradle.kts` with `java-gradle-plugin`, `maven-publish`, Kotlin DSL or Java sources (pick one and stay consistent — spec doesn't mandate). (Kotlin DSL, Java sources, single `plugin/` subproject.)
- [x] Plugin descriptor: id `me.roundaround.allay`, group `me.roundaround`, artifact `allay`, implementation class wired (§2). (`base.archivesName` + publication `artifactId` override pin the coordinates.)
- [x] `settings.gradle.kts` with project name `allay`. (Plus `foojay-resolver-convention` for toolchain auto-provisioning.)
- [x] `gradle.properties` for the plugin's own build (its version, JVM args). (`allay_version=0.1.0-SNAPSHOT`, configuration cache + parallel + caching enabled.)
- [x] CI workflow that runs `./gradlew build --configuration-cache` on every PR. (`.forgejo/workflows/build.yml` with `--warning-mode=fail`.)
- [x] `publishLocal` smoke test: applying the plugin in a throwaway project from Maven Local succeeds. (Functional test applies the plugin via `plugins { id("me.roundaround.allay") }` under `--configuration-cache`; `publishToMavenLocal` produces the spec-correct coordinates and marker.)

## Phase 1 — Public API JAR (§7)

Goal: the `api`-classifier JAR consumer code compiles against. Ship-blocking because every later phase wires it onto `compileOnly`/`testCompileOnly` (§5.3).

- [x] `@Entrypoint(value)` — `TYPE`/`METHOD`/`FIELD`, `CLASS` retention. String constants: `MAIN`, `CLIENT`, `SERVER`, `PRE_LAUNCH`, `MOD_MENU` (§7.1).
- [x] `@MixinEnv(value)` — `TYPE`, `CLASS` retention. Enum: `COMMON`, `CLIENT`, `SERVER` (§7.2).
- [x] `@InjectedInterface` — `TYPE` (interfaces only), `CLASS` retention (§7.3).
- [x] Configure `api` classifier publication. (Custom `api` source set; published as `me.roundaround:allay:<v>:api` and `:api-sources`.)
- [x] ABI-stable contract test (lock the descriptors, fail CI if changed without bumping major). (`ApiContractTest` reflects on `@Target`/`@Retention`/members + asserts the `@Entrypoint` constant values and `MixinEnv.Env` variant set.)

## Phase 2 — Plugin lifecycle and configurator framework (§2)

Goal: the plugin applies cleanly, registers extensions and tasks, and reads properties — without touching the filesystem at configuration time.

- [x] `AllayPlugin.apply(Project)`:
  - Logs Allay's own version at lifecycle level (§2.1). (Reads `/me/roundaround/allay/version.properties`, stamped by `processResources`.)
  - Logs resolved RoundaLib version after evaluation (or `(None)`). (Currently always `(None)` — Phase 3 will fill in the real value once the DSL exists.)
  - Applies `java-library`, the shading plugin; applies `maven-publish` only when Maven creds are set. (`java-library` always, `maven-publish` conditional. **Shading plugin deferred to Phase 11**: pulling `com.gradleup.shadow` in before any phase actually shades would bloat consumer classpaths for nothing.)
- [x] `Configurator` interface; sequential application of the configurator list (§2.2). (`me.roundaround.allay.config.Configurator`, `CorePluginsConfigurator` is the only implementation so far.)
- [x] Required-property validation with a clear failure message: `group_id`, `mod_id`, `mod_version`, `minecraft_version`, `loader_version` (§3.1). (`AllayProperties.validateRequired()` collects every missing key into one message.)
- [x] Optional-property reader with documented defaults (§3.2). (`AllayProperties` exposes `Provider<T>` for every key with `.orElse(default)` baked in.)
- [x] `loader` property resolves to an active `LoaderProfile` at apply time. Default `"fabric"`. Unknown loader id fails with a clear "loader must be one of {fabric|neoforge|forge|quilt}" message. The resolved `LoaderProfile` is passed into Compilation + RunConfig configurators (GameArtifact stays loader-agnostic per Mojang's loader-independent artifact pipeline).
- [x] `allay_disabled` property gates the entire chain. When `true`, plugin applies `java-library` only + logs a clear "Allay disabled for this project" lifecycle line + skips required-property validation + skips every configurator.
- [x] **Test:** an empty consumer with the five required props applies the plugin successfully under `--configuration-cache` (no cache-store warnings, no config-time I/O). (Functional suite covers happy path, cache reuse, and missing-property failure listing every key.)
- [~] **Test:** a multi-loader sample build (`fabric/` + `neoforge/` + `forge/` subprojects) where `neoforge/` and `forge/` set `allay_disabled=true` builds the `fabric/` subproject cleanly under `--configuration-cache` without dragging the disabled subprojects into resolution failures. (Single-project disabled-state test covers the gate behavior; a true multi-subproject end-to-end test is a follow-up that pairs naturally with the example consumer suite in Phase 19.)

## Phase 3 — DSL extension surface (§4)

Goal: every DSL element from the spec exists and is wired to a backing model — even if downstream features still no-op.

- [x] `allay { }` extension and `ExtensionsConfigurator`. (`AllayExtension` constructs sub-blocks via `ObjectFactory.newInstance`; `ExtensionsConfigurator` registers it.)
- [x] `library { coordinates, version, local, perLoader, modules, moduleDependencies }` (§4.1). Library identity (`{libGroup}, {libId}`) parsed from `coordinates` (default `me.roundaround:roundalib`), threaded through every place the bundling pipeline emits a name (artifact resolution, `BundleInfo` FQN, Shadow relocation, asset rewrite, bundle configuration name). `perLoader=true` adds a loader segment to per-module artifact IDs (`{libId}-{loader}-{module}`) for libraries with a per-loader axis. `modules` is `Set<String>` and `moduleDependencies` is `Map<String, Set<String>>`; transitive expansion happens at task time. (Originally landed with a hardcoded `LibModule` enum (RoundaLib-only); refactored when ALLAY_CHANGES.md surfaced the Trove requirements.)
- [x] `constants { setEnabled, put, putAll, clear }` accepting only the supported primitive types (§4.2). (Type validation + null/blank rejection at `put` time.)
- [x] `variants { create(vararg), clear }` with `BASE`/empty filter (§4.3). (Case-sensitive; declaration order preserved.)
- [x] `annotations { entrypoints, mixins, injectedInterfaces }` parent/child enable propagation rules (§4.4). (Bidirectional: parent → children disables effective state, all-children-off → parent effective off.)
- [x] `configureForLibrary()` flag (§4.5). (Plain boolean on `AllayExtension`.)
- [x] `modrinth { projectId, dependencies { required/optional/incompatible/embedded } }` (§4.6). (`PlatformDependencies<String>` shared with CurseForge.)
- [x] `curseforge { projectId, dependencies { … } }` (§4.7). (`PlatformDependencies<Integer>`.)
- [x] `release { descriptionFile, changelogFile, versionType, gameVersions, loaders, sourcesJar }` with default-derivation rules (§4.8). (Property surface only — defaults that need project state defer to Phase 14/15.)

## Phase 4 — Compilation, repositories, dependencies (§5.1–§5.3)

- [x] `CompilationConfigurator`:
  - Project group `= group_id`; version `= {mod_version}+{minecraft_version}`.
  - Archive base name `= mod_id`.
  - All `JavaCompile` tasks: encoding UTF-8, `--release` from `java_version` (default 25). (Uses `tasks.withType(...).configureEach` for lazy/cache-safe wiring; predecessor used eager `forEach`.)
  - `withSourcesJar()`.
- [x] Repositories registered in `afterEvaluate` (§5.2):
  - Shared mod-author repo (always). (`https://maven.rnda.dev/releases/`)
  - **Active loader's official Maven (always; URL from `LoaderProfile`).** Fabric → FabricMC; NeoForge → NeoForged; Forge → MinecraftForge; Quilt → QuiltMC.
  - ModMenu repo when `mod_menu_version` set AND `loader=fabric|quilt`. (`https://maven.terraformersmc.com/releases/`)
  - Maven Local with **exclusive content filter** (library group when `library.local`; plugin group when `allay_plugin_maven_local`). (Single combined filter covers both cases.)
- [x] Always-on dependencies: JetBrains annotations + plugin API jar on `compileOnly`/`testCompileOnly` (§5.3). (Plugin api version respects `allay_plugin_snapshot` × `allay_plugin_maven_local` matrix.)
- [x] **Per-loader launcher dep** on `implementation` (always). Coordinate from `LoaderProfile.launcherCoordinate()`: `net.fabricmc:fabric-loader`, `net.neoforged:neoforge`, `net.minecraftforge:forge`, `org.quiltmc:quilt-loader` (stretch).
- [x] Conditional dependencies (loader-scoped — only consulted on the loaders that have an analogous concept):
  - Loader JUnit harness (`init_loader_testing`): `fabric-loader-junit` for `loader=fabric`, `net.neoforged:testframework` for `loader=neoforge`, `net.minecraftforge:testframework` for `loader=forge`. Quilt piggybacks on the Fabric harness (Quilt loader is binary-compatible with Fabric).
  - Fabric API (`fabric_version`, `+`-aware): `loader=fabric|quilt` only.
  - ModMenu (`mod_menu_version`, compileOnly toggle): `loader=fabric|quilt` only.
  - DevLogin (`dev_login_version`): `loader=fabric|quilt` only.
  - QSL (`qsl_version`): `loader=quilt` only — placeholder coordinate (`org.quiltmc:qsl`) until verified against a real Quilt consumer.
- [x] **Test:** `./gradlew dependencies` shows the right configurations populated for a sample consumer. (8-case functional suite: minimum config, all optionals, mod_menu_compile_only override, +-prefixed fabric_version pass-through, per-loader launcher swap for neoforge / forge / quilt, unknown loader rejection, repo dispatch via inline printRepos task.)

## Phase 5 — Game artifact resolution (§5.15)

Goal: replace the upstream toolchain. Every download is its own task with hash-verified inputs.

- [x] `fetchVersionManifest` — Mojang `version_manifest_v2.json`, ETag-cached at `{gameCache}/version_manifest_v2.json`. (Sends `If-None-Match` on subsequent runs; 304 short-circuits with mtime preserved.)
- [x] `fetchVersionMetadata` — per-version JSON, SHA-1 verified, at `{gameCache}/versions/{version}/version.json`.
- [x] `fetchGameJars` — `client.jar`, `server.jar`, SHA-1 verified.
- [x] `resolveGameLibraries` — parse `libraries[]` with `os`/`arch` rule filtering; wire onto `runtimeOnly`. Native archives feed `extractNatives`. (Wired via the `minecraft` configuration that extends `runtimeOnly`. Native JARs are emitted into a sidecar list at `{gameCache}/versions/{version}/natives.txt` for `extractNatives` to consume.)
- [x] `fetchAssetIndex` — `{gameCache}/assets/indexes/{indexId}.json`. (The output dir is a `@OutputDirectory`; the file inside is named at execution time after the parsed `assetIndex.id`, which differs from `minecraft_version` in older versions.)
- [x] `fetchAssets` — Worker API parallel downloads, hash-verified, Mojang-conventional `objects/{2-char}/{full-hash}` layout. (One work unit per asset, `noIsolation` because these are I/O-bound; per-asset cache-hit short-circuit suppresses unnecessary network requests.)
- [x] `extractNatives` — per-platform extraction to `{gameCache}/natives/{version}/{platform}/`. (Reads the sidecar list from `resolveGameLibraries`; skips `META-INF/` entries.)
- [ ] `patchGameJarForInjection` (conditional) — only when loader needs the patch baked in pre-launch. **Deferred** — most loaders (including Fabric on 26.1+) apply interface injection at runtime; this task can be added when the first loader that needs pre-launch patching is supported.
- [x] `GameArtifactConfigurator` wires all outputs onto the `minecraft` configuration. (`minecraft` config extends `compileOnly` + `runtimeOnly` in `afterEvaluate` so the game JAR is on consumer classpaths automatically.)
- [x] Hash-mismatch behavior: fail loud, no silent retry/fallback. (Single home in `MojangDownloader.downloadVerified`; surfaces both expected and actual hashes; no file written on mismatch.)
- [x] `cleanGameArtifacts` task (§6) wipes `{gameCache}`. (Single Delete task; one wipe clears everything for every project on the same Gradle user home.)
- [ ] **Test:** cold-cache resolution from scratch, then warm-cache UP-TO-DATE on second run; toggle network off after warmup. **Partial** — unit tests cover every fetcher's network behavior against a localhost `HttpServer`, including cache-hit short-circuit; a true cold-→-warm end-to-end test against the real Mojang CDN is left out of CI to keep the suite hermetic and fast. A maintainer-run smoke script can exercise it manually.

## Phase 6 — Run configuration generation (§5.16)

- [x] Loader catalog (loader name → main class per side). (`me.roundaround.allay.runs.LoaderProfile` carries FABRIC + NEOFORGE + FORGE + QUILT entries with main class + repo + launcher coordinate + manifest filename + dev JVM arg + per-loader `clientLaunchTarget()`/`serverLaunchTarget()`. Fabric/Quilt main classes ARE the launcher entry points; NeoForge 26.1+ uses `net.neoforged.fml.startup.Client` / `Server` with no launch-target prefix; Forge currently still uses `cpw.mods.bootstraplauncher.BootstrapLauncher` + `--launchTarget` pending verification of its 26.1 userdev shape. The LoaderProfile main classes are FALLBACK values; the userdev `runs.{type}.main` field wins on NeoForge / Forge when present — see Phase 6e below.)
- [ ] `generateRunConfigs` produces:
  - IntelliJ XML at `.idea/runConfigurations/{name}.xml` when `.idea/` present (merge, don't clobber edits).
  - Eclipse `.eclipse/launches/{name}.launch` when `.project` present.
  - VS Code entries appended to `.vscode/launch.json` when `.vscode/` present.
  - **Deferred**. The canonical JavaExec form below works in any environment regardless of IDE detection; IDE writers are an ergonomics improvement that can land incrementally.
- [x] `runClient`, `runServer` `JavaExec` tasks always present (canonical form), depending on `assemble`, `fetchAssets`, `extractNatives`.
- [x] Per-config payload: classpath (game JAR + libs + loader libs + main outputs + include-jar mods), JVM args (`-Xmx2G`, `-Djava.library.path`, active loader's dev marker via `LoaderProfile.developmentJvmArg()`, plus userdev jvmArgs on NeoForge/Forge), system properties (from userdev `runs.{type}.props`), environment variables (from userdev `runs.{type}.env` with token substitution at task time), program args (Fabric/Quilt: legacy hand-rolled `--gameDir` / `--assetIndex` / `--version` / etc.; NeoForge/Forge with userdev: every arg from the userdev `args` list with `{asset_index}` / `{assets_root}` / `{source_roots}` / `{natives}` / `{mc_version}` substitution at task-execution time), working dir `{projectDir}/run/`. (Native lib path + `--assetsDir` + the userdev `args`-list resolver each ship as named `CommandLineArgumentProvider` classes so they serialize cleanly into the configuration cache; environment vars with tokens use a named `Callable<String>` for the same reason. JVM/main-class/dev-marker dispatch is per-loader.)
- [x] **Phase 6e — Userdev runs.{type} integration (NeoForge / Forge).** `LoaderUserdevRunsValueSource` reads the `runs.{client,server,clientData,serverData}` block from the userdev `config.json` and surfaces one `UserdevRunConfig` record per declared run type, with `mainClass` + `args` + `jvmArgs` + `systemProperties` + `environment`. Token substitution (`{asset_index}` from version metadata; `{assets_root}` from `GameCachePaths.assetObjectsDir`; `{source_roots}` from main source set output joined with `File.pathSeparator`; `{natives}` from `GameCachePaths.nativesDir`; `{mc_version}` from `properties.minecraftVersion`) runs at task-execution time so the unresolved templates serialize into the configuration cache. The legacy `--launchTarget` prefix and hand-rolled program args (Mojang-vanilla-launcher shape) are skipped on the userdev path — `fml.startup.Client` doesn't accept either. End-to-end userdev validation against a real NeoForge build (`:trove-bundle-test-neoforge:runClient` or equivalent) is in `scripts/maintainer-smoke.md` because it requires OpenGL on the host.
- [ ] DevLogin sibling: `clientWithDevLogin` when `dev_login_version` set (§5.12). **Deferred** — pairs with the IDE-writer work above.
- [ ] Per-variant siblings: `client-{variant}`, etc., set `activeVariant` (§5.16). **Deferred** — waits for Phase 10 variants.

## Phase 7 — Constants generation (§5.7)

- [x] `generateConstants` writes `{groupId}.{modId-as-dots}.generated.Constants` with the always-included keys + user-defined values; `@SuppressWarnings("unused")`, private no-arg constructor; `@NotNull` on Strings. (Float/Double NaN + ±Infinity formatted as their Java keyword forms; chars/longs/floats/bytes/shorts get the appropriate suffix or cast.)
- [x] When variants > 1, also emit `Variant` enum: `BASE` carries id `""`; others carry `Util.toUpperSnakeCase(name)`; `toString()` returns `id`. (Enum constant name and id field both use `toUpperSnakeCase` per spec.)
- [x] `Constants.ACTIVE_VARIANT` initial value driven by `activeVariant` property.
- [x] `@OutputDirectory` `{buildDir}/generated/sources/java/`; `srcDir(taskProvider)` wires `compileJava` lazily. (Sub-dir `{buildDir}/generated/sources/java/constants/` so future generators — Phase 11's `generateBundleInfo` — can own their own `@OutputDirectory` without conflict.)
- [x] Disabled when `setEnabled(false)` and no variants; respect §5.7 toggles. (Constants emitted when `constants.isEnabled()` OR `variants.hasUserVariants()`; Variant emitted when variants present; both disabled in library mode via `configureForLibrary()`.)

## Phase 8 — Annotation processing (§5.6)

- [x] ASM-based class scanner (NOT the JVM annotation processor API). (`me.roundaround.allay.annotations.ClassFileScanner`, accumulator-pattern instance scans dirs and JARs alike.)
- [x] Project class corpus: `@Entrypoint` (class/method/field reference encoding), `@Mixin` targets (string-literal targets verbatim, inner classes collapsed to outer), `@MixinEnv`, `@InjectedInterface`.
- [ ] Game class corpus: scan only mixin-targeted classes for the loader's `@Environment`. **Deferred to Phase 8b** — needs `fetchGameJars`'s output threaded into the task and a refinement pass that overrides `mixinEnvOverrides` only when no explicit `@MixinEnv` was set. The substrate is here: `ScanResult.allMixinTargets()` returns the union of every mixin target, ready for Phase 8b's lookup.
- [ ] Library JAR corpus: scan every JAR on `{libId}Bundle` with the same rules as project classes (folds library mixins into consumer FMJ). **Deferred to Phase 11** — same `scanner.scan(Path)` call, just needs the bundle configuration's resolved files threaded into the task.
- [x] Mixin environment auto-detection rules (§5.6): `@MixinEnv` wins → all targets agree → `mixins` (common) for disagree/missing. (Override path is implemented; the "all targets agree" path lands with Phase 8b game-class scanning.)
- [x] Output serialized to `{buildDir}/allay/annotations/out.json`. (Renamed from spec's `out.txt` since the content is JSON — matching extension makes the schema obvious to anyone opening the file. Phase 9's `populateModResources` will read this path.)
- [x] `processAnnotations` task: `@InputFiles` for project classes (`@OutputFile` for `out.json`); depends on `compileJava`. (Game JAR + library JAR `@InputFiles` land with Phase 8b / Phase 11 respectively.)
- [x] Skipped entirely if all annotation features disabled. (Task always registered; `setEnabled(false)` applied in `afterEvaluate` based on `AnnotationsExtension.isEnabled()` — which already encodes the bidirectional propagation rules.)

The scanner output is loader-agnostic — `ScanResult` records entrypoint refs, mixin targets, and injected-interface→target mappings as raw FQN strings without committing to any particular manifest format. The per-loader interpretation (which manifest section each entrypoint type maps to, which interface-injection key receives the resolved entries) lives in Phase 9 and Phase 13.

## Phase 9 — Resource population (§5.5)

Reads `out.json` from Phase 8 and produces the merged resources Shadow/processResources will consume. The lang and mixin config steps are loader-agnostic; the **mod manifest patching** step dispatches per-loader.

- [x] Lang merging (loader-agnostic): per-language sort by key, `${modId}` template expansion, output `assets/{modId}/lang/{lang}.json`. (`LangFileMerger` with 10 unit tests.)
- [x] **Mod manifest patching** — dispatch on active `LoaderProfile.modManifestPath()` (Fabric, NeoForge, Forge done; Quilt stretch remains):

  | Loader | Manifest path | Format | Library |
  |---|---|---|---|
  | Fabric | `fabric.mod.json` | JSON | Gson (already in deps) |
  | NeoForge | `META-INF/neoforge.mods.toml` | TOML | `com.electronwill.night-config:toml` (parity with what Forge/NeoForge themselves use to parse `mods.toml`; planned-replacement dep — see Roadmap) |
  | Forge | `META-INF/mods.toml` | TOML | same as NeoForge |
  | Quilt (stretch) | `quilt.mod.json` | JSON | Gson |

  Per-loader `ManifestPatcher` interface (✅ landed) with implementations: `FabricManifestPatcher` (✅ landed, 12 unit tests), `TomlManifestPatcher` (✅ landed; serves both NeoForge and Forge via the loader-id constructor parameter, 10 unit tests), optional `QuiltManifestPatcher` (TODO — stretch). When the active loader has no patcher yet, `populateModResources` logs a one-time warning and skips ONLY the manifest step — lang merge + mixin config gen still run so disabled-patcher subprojects keep partial Allay value. Common contract:
  - **Entrypoints.** Fabric/Quilt: merged into the existing `entrypoints` map; types sorted in deterministic order (`main, client, server, preLaunch, modmenu, then any unknown types alphabetically`). NeoForge/Forge: silently skipped — those loaders use `@Mod`-annotated classes discovered by FML at runtime, so there's no manifest entry to populate. (Auto-translation from `@Entrypoint` to a synthesized `@Mod` annotation isn't in scope; consumers carry their own `@Mod` class.)
  - **Mixin configs.** Fabric/Quilt: one entry per discovered package, added to top-level `mixins` array (sorted). NeoForge/Forge: one `[[mixins]] config` entry per discovered package (sorted, deduped against existing entries).
  - **Resolved injected interfaces** → per-loader interface-injection key. The `ManifestPatcher.patch(...)` return type now carries an optional list of sidecar files so the TOML loaders can ship the JSON map alongside the manifest (the populate task writes both):
    - Fabric (✅): inline at `custom["loom:injected_interfaces"]` (slashes for class names).
    - NeoForge / Forge (✅): set `interfaceInjections = "META-INF/interface_injections.json"` on the `[[mods]]` entry; sidecar JSON file (same target → interfaces shape Loom uses, slashed names) emitted at the conventional path.
    - Quilt (stretch): `quilt_loader.injected_interfaces` — matches Quilt's documented schema.
  - **Description footer**: append `Built with Allay v{version}.` if not already present. Field varies — Fabric/Quilt: top-level `description`; NeoForge/Forge: `description` under `[[mods]]`. Idempotent on rerun for both formats.
  - **Game-version dependency.** Fabric: `depends.minecraft = {gameVersion with patch → *}`. NeoForge/Forge: `[[dependencies.{modId}]]` entry with `modId="minecraft"`, `versionRange="[{minecraftVersion},)"`, `type="required"`. Existing entries preserved.
  - **Loader-API dependency.** Fabric: `depends.fabric-api = *` when `fabric_version` set. NeoForge/Forge: `[[dependencies.{modId}]]` entry with `modId={loader}`, `versionRange="[{loader_version},)"`. Quilt: `depends.quilt_loader` plus optional `quilt_standard_libraries` when `qsl_version` set.
  - **Top-level defaults.** Fabric: `schemaVersion`, `id`, `version`, `icon`, `environment`. NeoForge/Forge: top-level `modLoader="javafml"`, `loaderVersion="[X,)"`; `[[mods]]` entry `modId`, `version`, `displayName`, `logoFile`. All defaults use `${modId}` / `${version}` tokens that get expanded in a final string-level pass.
- [x] Mixin config generation per package containing a mixin (path-segment-named `mixin`) — **loader-agnostic** (SpongePowered Mixin is universal). (`MixinConfigGenerator` with 10 unit tests.)
  - Reads existing config if present (preserves user-set top-level keys like `compatibilityLevel`); otherwise stub with `required: true`, `minVersion: "0.8"`.
  - Buckets discovered mixins by environment, sorts class names alphabetically; canonical key order `mixins → client → server → other (alpha)`.
  - Only the *reference* to the config from the manifest differs by loader — handled in the manifest patching step above.
- [x] `populateModResources` task: `@OutputDirectory` `{buildDir}/allay/resources/`. Wired into `processResources` with INCLUDE duplicate strategy. The output mod-manifest filename matches the active loader's manifest path.
- [x] Disabled when `configureForLibrary()` is set.

## Phase 10 — Variant builds (§5.10)

- [x] `variantJars` consumes `jar` and `sourcesJar` outputs, produces one binary + one sources JAR per non-BASE variant under `{buildDir}/variants/`.
- [x] Naming rule: `{base}-{variant}.jar`, `{base}-{variant}-sources.jar`.
- [x] Per-JAR rewrite (zip filesystem):
  - **Active loader's mod manifest** (path from `LoaderProfile.modManifestPath()`): per-loader `VariantManifestUpdater` dispatches — `FabricVariantManifestUpdater` (JSON) for Fabric/Quilt, `TomlVariantManifestUpdater` for NeoForge/Forge. Appends ` ({variant})` to `name`/`displayName`; injects `Mod variant: {variant}.` into description before the "Built with…" footer (line separators preserved). Sources JAR has no manifest, so this is a no-op there.
  - `META-INF/MANIFEST.MF`: upserts `Allay-Variant: {variant}` via line-based rewriter (avoids `java.util.jar.Manifest` ordering quirks).
  - `Constants.class`: `ConstantsClassRewriter` ASM-rewrites the `<clinit>` `GETSTATIC` matching SPEC's `…Variant` internal-name + `…Variant;` descriptor rule. Warns when missing.
  - `Constants.java` (sources JAR): `ConstantsSourceRewriter` does the textual rewrite of the `ACTIVE_VARIANT` initializer's RHS.
  - Variant constant name passes through `Util.toUpperSnakeCase` so `"alpha-test"` → `ALPHA_TEST` (matches Phase 7's `Variant` enum constant naming).
- [x] BASE variant is unmodified input (no copy). The canonical `jar`/`sourcesJar` outputs ARE the BASE pair; `variantJars` only produces the non-BASE entries.
- [x] Wire `variantJars` into `assemble` and `GenerateModuleMetadata`. (`assemble` dependency wired in Phase 10; `GenerateModuleMetadata` wiring landed with Phase 14 via `GenerateModuleMetadataAdapter.dependsOnVariantJars(...)` — adds the dep on every `GenerateModuleMetadata` task so the `.module` file picks up variant artifacts.)

## Phase 11 — Library bundling and shaded JAR (§5.4, §5.9)

This phase is large; split sub-tasks by concern.

Every name below is derived from the active library's `LibraryIdentity` (parsed from `library.coordinates`). The example values in parentheses use RoundaLib (`me.roundaround:roundalib`); a different library would substitute its own `{libGroup}/{libId}` everywhere.

### 11a — Resolution
- [x] `{libId}Bundle` configuration (e.g. `roundalibBundle`, `troveBundle`); non-transitive past the library's own module graph. (Created via `configurations.create()` + `setCanBeConsumed(false)` + `setCanBeResolved(true)`; Gradle 9 deprecates `setVisible(false)` so it's omitted — visibility is irrelevant for non-published configs.)
- [x] Per-module artifact coordinates: `{libGroup}:{libId}-{module}` or `{libGroup}:{libId}-{loader}-{module}` when `library.perLoader=true`. (Built from `LibraryIdentity.moduleArtifactId(...)` so the perLoader axis flows through; `LibraryExtension.fullVersion(mc)` adds the `+game-version` suffix.)
- [x] Sources JAR resolved on a separate configuration suitable for IDE attach (NOT added to any source set). (`{libId}BundleSources` with `:sources` classifier per coord; uses the single-string colon form since the multi-string `Map<String,String>` form is deprecated in Gradle 9.)

### 11b — `generateBundleInfo` (§5.7)
- [x] Writes `{libPackagePrefix}.gen.BundleInfo` (e.g. `me.roundaround.roundalib.gen.BundleInfo`) into the consumer's main source set with `MOD_ID`, `GROUP_ID`, `VERSION`, `MINECRAFT_VERSION`, `FULL_VERSION`. (FQN comes from `LibraryIdentity.bundleInfoClass()` — read lazily via `project.provider` so the value materializes after the consumer's `library.coordinates` assignment.)
- [x] Output path follows `{buildDir}/generated/sources/java/bundle-info/{libGroup-as-path}/{libId}/gen/BundleInfo.java`. (Sub-dir matches the per-generator convention Phase 7 established with `generated/sources/java/constants/`.)
- [x] Same `srcDir(taskProvider)` wiring pattern as `generateConstants`.
- [x] Always-registered, disabled in `afterEvaluate` when library inactive or library mode (matches the pattern Phase 10 settled on for `variantJars` — registering inside `afterEvaluate` makes `tasks.named` lookups from build scripts fail at config time).

### 11c — Lang merging from library JARs (§5.4 step 4)
- [x] During `populateModResources`, read `assets/{libId}/lang/` from each bundled library JAR; expand `${modId}`; merge with project lang; output under `assets/{modId}/lang/`. (`LibraryLangExtractor` walks each JAR via the zip filesystem and stages entries to `outputDir/.library-lang-extract/{jarBaseName}/{filename}` so multiple JARs shipping the same `en_us.json` don't collide on disk before `LangFileMerger` groups by filename.)
- [x] Library lang sources come BEFORE project sources in the merge list, so on key collisions the project wins (SPEC §5.4 step 4 "consumer overrides library").
- [x] Library originals excluded from Shadow output (handled by Phase 11e's `task.exclude("assets/{libId}/lang/**")`).
- [x] Staging dir wiped before extraction (so stale entries from previous builds don't sneak in) AND after merging (so it never ships in the JAR).

### 11d — Library mixin config discovery (§5.4 step 5)
- [x] Parse each library JAR's mod manifest (per-loader dispatch in `LibraryMixinExtractor.readMixinFilenamesFromManifest`: Fabric/Quilt JSON `mixins[]` array — including the object form `{"config": "...", "environment": "..."}` — and NeoForge/Forge TOML `[[mixins]] config = "..."`); for each referenced `.mixins.json`: read it, rewrite `package` from `{libGroup}.{libId}.*` to `{groupId}.{modId}.{libId}.*` (matching the Phase 11e Shadow relocation), write into `populateModResources` output with the `{modId}.` filename prefix, and add the renamed filename to `mixinConfigFilenames` so the consumer manifest patcher references it.
- [x] Library originals excluded from Shadow output via Phase 11e's `task.exclude("*.mixins.json")` + per-loader manifest excludes.
- [x] `PopulateModResourcesTask` gains two new `@Optional` inputs: `libraryPackagePrefix` and `relocatedLibraryPackagePrefix`. Both wired lazily via `properties.groupId.zip(properties.modId, ...)` so configuration-cache serialization captures the property values.

### 11e — Shaded JAR (§5.9)
- [x] Disable standard `jar` task in this mode; rewire `assemble` onto the shaded JAR.
- [x] Include all library JAR `.class` files and non-excluded resources.
- [x] Relocate `{libPackagePrefix}.*` → `{groupId}.{modId}.{libId}.*` in bytecode.
- [x] Resource path rewrite at copy time: `assets/{libId}/` → `assets/{modId}/`. (Uses `RelativePath.parse(true, ...)` — the `getRelativeSourcePath().getParent().append(true, ...)` form CONCATENATES rather than replaces; verified the hard way during bring-up.)
- [x] Excludes: `assets/{libId}/lang/**`, library `*.mixins.json`, every loader's mod manifest filename (`fabric.mod.json`, `META-INF/neoforge.mods.toml`, `META-INF/mods.toml`, `quilt.mod.json`), library stub `BundleInfo.class`.
- [x] `doLast` `relocateJsonResources` opens the assembled JAR as a zip filesystem and applies the relocation rule to text content of remaining `*.mixins.json` (at the JAR root) and the consumer's mod manifest (Shadow only rewrites bytecode).
- [x] `mergeServiceFiles()`.
- [x] Include root `LICENSE` as `LICENSE_{modId}`.
- [x] Set `Allay-Plugin-Version` manifest attribute.
- [x] Set archive classifier to `""` (overrides Shadow's default `"all"`).
- [x] **Apply timing**: Shadow plugin applied at plugin-apply time (not afterEvaluate) so build scripts can reference `shadowJar` via `tasks.named<ShadowJar>("shadowJar") { ... }` at config time, AND the configurator's own `tasks.named` configuration action is registered in `apply()` so it runs BEFORE consumer customizations — consumer overrides win on conflict.

### 11f — Library mode (§4.5)
- [x] `configureForLibrary()` disables `populateModResources`, `generateConstants`, `generateBundleInfo`, and the shaded JAR task. Library publishes a normal `jar` (standard `jar` STAYS enabled in library mode). (Contract satisfied cumulatively by the library-mode branches in 11b/11c/11d/11e — confirmation test in `LibraryBundleConfiguratorFunctionalTest.libraryModeKeepsStandardJarEnabledAndDisablesEverythingBundlingSpecific` exercises all five tasks at once.)

## Phase 12 — Dev world preparation (§5.11)

- [x] `prepareDevWorld` task targeting `{projectDir}/run/` by default. (Always-registered, loader-agnostic; same task is useful for client OR server work.)
- [x] `options.txt`: known-key rewrite preserving unknown keys; defaults `overrideWidth: 1920`, `overrideHeight: 1080`, `soundCategory_master: 0.69`, `soundCategory_music: 0.0`. (`OptionsTxtWriter` is a pure-string-in/out helper. In-place rewrite preserves unknown-key positions; missing known keys append at the end in canonical order. Comment lines, blank lines, and value-internal colons all preserved verbatim. **Predecessor bug fixed**: it had width/height/sound *properties* but ignored them and used hardcoded literals during rewrite — Allay's writer honors the configured values.)
- [x] `eula.txt`: Java `Properties` file with `eula=true`. (Uses `Properties.store(...)` rather than hand-written line emission so the file shape — including the timestamp comment line — matches what Minecraft itself produces.)
- [x] Per-property toggles: `initializeOptionsTxt`, `overwriteOptionsTxt`, `initializeEulaTxt`, plus per-value overrides for the four `options.txt` defaults. (All eight live as `@Input Property<...>` on the task itself; consumers customize via `tasks.named<PrepareDevWorldTask>("prepareDevWorld") { ... }`. No separate DSL extension — adding one is a no-op refactor if a consumer asks.)

## Phase 13 — Source-tree interface-injection updater (§5.13)

- [x] `updateInterfaceInjections` task scans **source files** with simple regex (imports, package, class decl, `@Mixin(value=…)`, `implements`). Loader-agnostic; the scan itself doesn't care which loader the project targets. (`SourceFileScanner` returns a record per file: `className` FQN, `hasInjectedInterface`, `mixinTargets`, `implementsClauses`. Simple names in targets/implements resolve via the file's imports first, falling back to the file's package — same rule javac uses.)
- [x] Resolves which interfaces inject into which target classes; writes the result into the active loader's source manifest at the loader-specific interface-injection key:
  - Fabric (`fabric.mod.json`): `custom.loom:injected_interfaces` — class names use slashes. ✅ `FabricSourceManifestUpdater` inverts the resolver's `interface → targets` map into the manifest's `target → interfaces` layout, sorts both axes alphabetically, and removes the section entirely (along with the `custom` parent if it goes empty) when the resolved set is empty.
  - NeoForge (`META-INF/neoforge.mods.toml`) and Forge (`META-INF/mods.toml`): ✅ `TomlSourceManifestUpdater` sets `interfaceInjections = "META-INF/interface_injections.json"` on the `[[mods]]` entry and emits a sidecar JSON file with the inverted, slashed map. Empty-resolve removes the key AND requests sidecar deletion. The `SourceManifestUpdater` interface returns an `UpdateResult` with both manifest content and sidecar writes/deletes; the Gradle task handles both.
  - Quilt (`quilt.mod.json`) — stretch; layout matches Quilt's documented schema (`quilt_loader.injected_interfaces`) but no Quilt-only consumer has driven it yet.
- [~] Invalidates the patched-game-JAR cache so the next build picks up the change. (No-op for now — Phase 5's `patchGameJarForInjection` is itself deferred. Lifecycle log notes that "the next build picks up the manifest change automatically." Cache invalidation lands together with the patcher when it does.)
- [x] No DSL toggle — the task is unconditionally registered (developer-invoked, no caching contract). Loader without a writer is the existing skip path.

## Phase 14 — Maven publishing (§5.8)

- [x] `PublishingConfigurator` registers `maven` publication with `groupId={group_id}`, `artifactId={mod_id}`, `version={fullVersion}` only when both `selfHostedMavenUser`/`Pass` are set. (Gating happens through `CorePluginsConfigurator` — `maven-publish` is only applied when creds exist, so the publication wiring naturally skips otherwise.)
- [x] Remote repo with `PasswordCredentials`. (Name = `RoundaroundMaven`, URL = `https://maven.rnda.dev/releases/`.)
- [x] After-evaluation primary artifact wiring:
  - Library mode / no-library: `java` software component (`publication.from(components.java)`).
  - Consumer bundling library: shaded JAR task (`publication.artifact(shadowJarTask)`). Going through `from(java)` would try to consume the `jar` task, which is disabled in bundling mode.
- [x] Per-variant: add binary + sources JAR from `variantJars` as additional publication artifacts; classifier `{variant}` for binaries, `{variant}-sources` for sources. Each artifact's `builtBy(variantJarsTask)` is set so Gradle realizes the variant outputs in the publish task graph. (Closes Phase 10's `[~]`-marked GenerateModuleMetadata wiring too — `GenerateModuleMetadataAdapter.dependsOnVariantJars(...)` adds the dep on every `GenerateModuleMetadata` task in the project so the `.module` file picks up the variant artifacts.)
- [x] `publishRelease`, `publishLocal` aliases (§6). (`publishLocal` → `publishMavenPublicationToMavenLocal`; `publishRelease` → `publishMavenPublicationToRoundaroundMavenRepository`.)
- [x] `openMavenLocalRepo` task (§6). (`OpenLocalMavenRepoTask` always registered — developer-convenience task that doesn't depend on creds. Reads `mavenLocal().getUrl()` at config time; resolves to `{mavenLocal}/{groupId-as-path}/{modId}/{fullVersion}/` at execution time and opens via the `Desktop` API.)

## Phase 15 — Mod hosting platform publishing (§5.14)

Three workflows are independently invocable. Build them separately.

### 15a — Workflow 1: initial upload
- [x] Modrinth client (auth via `modrinth_token`); upload version with metadata. (`ModrinthClient`. Bare token in `Authorization` header — NOT `Bearer`. `POST /version` with multipart body where `data` is the JSON metadata and each file is its own part using the filename as the multipart field name.)
- [x] CurseForge client (auth via `curseforge_token`). (`CurseForgeClient`. `X-Api-Token` header. `POST /api/projects/{id}/upload-file` with `metadata` JSON part + `file` binary part. Numeric file IDs returned.)
- [x] Artifact set resolution: primary JAR (shaded if bundling), one extra per non-BASE variant from `variantJars`, optional sources JAR per `release.sourcesJar`. (`ModHostingPublishingConfigurator` reuses the same shadow-vs-jar dispatch from `PublishingConfigurator`.)
- [x] Version metadata composition (display name `{modName} {fullVersion}`, version number, game versions, loaders, version type inference, changelog, dependencies). (`ReleaseMetadata` record. `ReleaseMetadata.inferVersionType()` reads `-alpha`/`-beta` suffixes for the version-type default.)
- [x] Variant attachments: variant filename is the unique multipart field name on Modrinth; CurseForge uses `parentFileID` to link additional files to the primary. CurseForge child uploads append the variant label to `displayName` ("`{modName} {fullVersion} (variant=ALPHA)`").
- [x] Cache returned IDs to `{projectCache}/release/published-versions.json` keyed by `{platform}:{fullVersion}`. (`PublishedVersionsCache`. CurseForge numeric file IDs stringified at the cache boundary so the JSON shape is uniform with Modrinth.)
- [~] Run platforms in parallel; independent failure reporting; non-zero exit on any failure. (Independent failure: each platform runs its own task. Parallelism: `publishMod` simply depends on both — Gradle parallelizes when `--parallel` is set, but Allay doesn't fork its own thread pool. Behavior matches the spec at the task-level granularity that matters.)
- [x] Tasks: `publishToModrinth`, `publishToCurseForge` (depend on `assemble`).

### 15b — Workflow 2: compatibility update
- [x] `updateCompatibility` task with Gradle command-line options: `--add-version` (repeatable), `--remove-version` (repeatable), `--replace`, `--version` (defaults to `fullVersion`), `--platform=modrinth|curseforge|all`. (CLI options via `@Option`. `addVersions` / `removeVersions` lists collected from repeated invocations.)
- [x] Modrinth: `PATCH /v2/version/{id}` with merged `game_versions`. Resolve version ID from local cache or by querying. (`ModrinthClient.findVersionId(...)` walks the project's versions list as a fallback when the cache is empty.)
- [x] CurseForge: best-effort `POST /api/projects/{id}/update-file` via `tryUpdateFileGameVersions(...)` — returns `false` on any error rather than throwing. The task logs the project URL + target gameVersions set on failure (per SPEC §5.14 workflow 2 CF clause). The CF gameVersions list always carries the loader + Java slugs alongside the MC versions (fixed slugs from `LoaderProfile` + `properties.javaVersion`) since CF's gameVersions array mixes all three.
- [x] Surface partial successes clearly; do not depend on `assemble`. (Outcomes accumulated into a list, logged at lifecycle level. Task has no `dependsOn("assemble")`.)

### 15c — Workflow 3: description refresh
- [x] `updateDescription` task; does not depend on `assemble`.
- [x] Source from `release.descriptionFile` (default `README.md`). Marked `@Optional` on the task input — when neither projectId is set, the task short-circuits without checking for the file (so projects that never publish mod-hosting can still register the task without a README).
- [x] Token expansion: `${MOD_ID}`, `${MOD_NAME}`, `${VERSION}`, `${MINECRAFT_VERSION}`, `${FULL_VERSION}`, `${GROUP_ID}`. (`DescriptionRenderer.buildBindings(...)`.)
- [x] Trim markers: `<!-- modpage:hide -->…<!-- /modpage:hide -->` stripped; `<!-- modpage:only -->…<!-- /modpage:only -->` whitelist semantics; markers themselves stripped from output. (`DescriptionRenderer.applyTrimMarkers(...)` — only-markers take precedence over hide-markers when both appear in the same file.)
- [x] Modrinth: `PATCH /v2/project/{id}` with new `body`. (`ModrinthClient.patchProjectBody(...)`.)
- [x] CurseForge: no API endpoint exists for project-body refresh. Per SPEC §5.14 workflow 3 CurseForge clause: write the rendered markdown to `{buildDir}/release/curseforge-description.md` + log a warn-level message with the project URL and paste instructions. Task succeeds (so the chained `publishMod` doesn't fail).

### 15d — Combined task
- [x] `publishMod` chains workflow 1 + 3 across all configured platforms; depends on `assemble`. Workflow 2 deliberately excluded (it targets prior versions). (Simple `Task` with `dependsOn(publishToModrinth, publishToCurseForge, updateDescription, "assemble")`.)

## Phase 16 — Cleanup tasks (§6)

- [x] `cleanAllayCache` — wipes `{projectDir}/.gradle/allay/` (per-project Allay cache; same dir Phase 15 stores `release/published-versions.json` under).
- [x] `deleteCachedPlugin` — wipes Allay's own artifact dir from Gradle's global module cache (`{gradleHome}/caches/modules-2/files-2.1/me.roundaround/allay`) AND the active library's group dir when one's opted in. Library group resolved at task-execution time via `Provider` so `library.coordinates` set in the build script body is reflected.
- [x] (`cleanGameArtifacts` already landed in Phase 5 — `GameArtifactConfigurator` owns it since that's the configurator with the cache directory it deletes.)

## Phase 17 — Standard task reconfiguration (§6 reconfiguration table)

- [x] `processResources`: `populateModResources` output as input source, INCLUDE duplicate strategy. (Wired in Phase 9 by `ResourcesConfigurator`.)
- [x] `jar`: include `LICENSE` as `LICENSE_{modId}`; set `Allay-Plugin-Version`. Disabled when shaded JAR active. (LICENSE + manifest attribute always-applied by `StandardTasksConfigurator`. Disable-in-bundling-mode lives in Phase 11e's `LibraryBundleConfigurator`, which also configures `shadowJar` with its own LICENSE + plugin-version handling so the bundling-mode artifact still carries them.)
- [x] `assemble`: depends on shaded JAR (when active) and `variantJars` (when variants). (Phase 11e via `LibraryBundleConfigurator`; Phase 10 via `VariantsConfigurator`.)
- [x] `compileJava`: lazy `srcDir` on `generateConstants` and (when applicable) `generateBundleInfo`. (Phase 7's `ConstantsConfigurator` and Phase 11b's `LibraryBundleConfigurator`.)
- [x] `test`: JUnit Platform with working dir `run/`, when `init_loader_testing` set. (`StandardTasksConfigurator` — both per-loader testing harnesses Allay wires in Phase 4 — `fabric-loader-junit` for Fabric, NeoForge/Forge `testframework` — run on the JUnit Platform engine.)

## Phase 18 — Configuration cache and reproducibility validation

- [~] CI matrix runs `./gradlew build`, `./gradlew runClient` (smoke), `./gradlew publishToMavenLocal` against a sample consumer mod with `--configuration-cache --warning-mode=fail`. (CI runs `gradle help` against both samples under those flags — verifies plugin apply + DSL evaluation cleanly. `gradle build` is deferred to `scripts/maintainer-smoke.md` because it triggers Phase 5's Mojang download chain (~100 MB on cold cache); `gradle runClient` needs OpenGL on the host so it's also a maintainer-script item; `gradle publishToMavenLocal` ditto.)
- [x] Second consecutive run is fully `UP-TO-DATE` and reads from the configuration cache. (CI workflow asserts via `grep -q "Reusing configuration cache"` on the second invocation against both samples.)
- [~] Exclusive content filter enforcement: a sample consumer with `library.local = true` must not resolve any non-library group from Maven Local. (Verified at the unit-config-time level in `CompilationConfiguratorFunctionalTest` since Phase 4. End-to-end resolve smoke is in `scripts/maintainer-smoke.md` because it requires a published-to-Maven-Local library artifact.)
- [~] Hash-mismatch test: corrupt a cached game JAR and confirm the build fails loudly. (Unit-tested at the `MojangDownloader.downloadVerified` level in Phase 5; the end-to-end "corrupt a cached JAR + re-run" is in `scripts/maintainer-smoke.md` because it requires populating the real Mojang cache first.)

## Phase 19 — Sample consumer mod (acceptance suite)

- [x] `examples/sample-consumer/` exercising: variants (`ALPHA` + `BETA`), mixins (`@MixinEnv(CLIENT)` override on `ClientHudMixin`), injected interfaces (`Mountable` + `EntityMixin implements Mountable` driving `updateInterfaceInjections`), entrypoints (`ModMain` MAIN, `ModClient` CLIENT), constants generation, Modrinth + CurseForge configuration. Library bundling shown in commented-out `library { ... }` block (uncomment once `sample-library` is published to Maven Local). ModMenu / DevLogin properties documented in gradle.properties as commented opt-ins.
- [x] `examples/sample-library/` using `configureForLibrary()` to demonstrate library-mode toggles + an `@InjectedInterface` source for downstream consumers to bundle.
- [~] CI builds both, asserts produced JAR contents (lang merged, mixin configs renamed, relocated namespace present, library originals absent). (CI runs `gradle help` to verify plugin apply; deeper JAR-content assertions are deferred to `scripts/maintainer-smoke.md` because they need a real `gradle build` against the Mojang download chain.)

## Phase 20 — Access wideners and access transformers (§5.17)

In scope for v1 across all three currently-targeted loaders. Because MC 26.1+ ships with non-obfuscated names, no mappings / remap step is needed — the file the consumer authors is the file the loader reads. Implementation lives mostly inside `populateModResources` (extending the per-loader manifest writer) and the existing library-bundling pipeline (parallel to the §5.4 mixin-config merge).

### 20a — Consumer-side discovery
- [ ] Fabric: detect `src/main/resources/{modId}.accesswidener`. Copy to populateModResources output dir verbatim.
- [ ] NeoForge / Forge: detect `src/main/resources/META-INF/accesstransformer.cfg`. Copy to populateModResources output dir verbatim.

### 20b — Manifest patching
- [ ] Fabric: when an AW exists in the output dir, add top-level `accessWidener: "{modId}.accesswidener"` to the generated `fabric.mod.json`.
- [ ] NeoForge / Forge: when an AT exists in the output dir, append a `[[accessTransformers]] file = "META-INF/accesstransformer.cfg"` table under the active `[[mods]]` entry in `META-INF/neoforge.mods.toml` / `META-INF/mods.toml`.
- [ ] Library mode (`configureForLibrary()`): skip the manifest patch — libraries don't declare these on their own manifest. The file itself still ships in the library JAR for downstream consumers to merge from.

### 20c — Library merging (Phase 11 integration)
- [ ] Fabric: walk each bundled library JAR for the file referenced by its own `fabric.mod.json` `accessWidener` field (typically `{libNamespace}.accesswidener` at the JAR root, but any path the library author chose). Read entries, union with the consumer's, dedupe on line equality (post-trim, ignoring comments). Header line (`accessWidener v2 named`) normalized to the consumer's version when present, else to the highest version seen across sources.
- [ ] NeoForge / Forge: walk each bundled library JAR for `META-INF/accesstransformer.cfg`. Same union/dedupe; AT format has no header so no normalization needed.
- [ ] Library originals stripped from Shadow output via the same scoped exclude mechanism as `*.mixins.json` (§5.4 step 5 in the current implementation): in the `from(bundle, copySpec -> ...)` block, exclude `*.accesswidener` and `META-INF/accesstransformer.cfg`.
- [ ] Merged file written to populateModResources output at the consumer's conventional path, then patched into the consumer's manifest as in 20b.

### 20d — Validation
- [ ] Augment `examples/sample-library/` (or add a new example library) with one widening entry; augment `examples/sample-consumer/` with its own widening entry.
- [ ] CI / maintainer-smoke asserts the consumer's bundled JAR contains a single merged AW/AT file at the conventional path with both entries, the manifest references it, and no `{libNamespace}.accesswidener` / library `accesstransformer.cfg` survives in the JAR.
- [ ] Trove's gui module's `GuiGraphicsExtractor.ScissorStack` access path is the natural real-world driver for this — the legacy roundalib path widened that nested class via Loom classtweaker; Trove currently routes around it with cached reflection (`GuiUtil.peekScissor`). With Phase 20 in place, that workaround can be revisited (no source change required for v5.0.0 — reflection is an acceptable steady-state — but the ergonomics improve once the AW path exists).

---

## Predecessor reference per phase

When implementing a phase, consult the named predecessor file at `../roundalib-gradle/src/main/java/me/roundaround/gradle/`. CLAUDE.md has the general guidance on what's safe to copy and what isn't.

- **Phase 4** — `configuration/CompilationConfigurator.java`: exclusive Maven Local content filter, dep-string formatting helpers, conditional ModMenu repo. Skip Loom-coupled bits (`addLoomDependencies`, `MINECRAFT` configuration, `LoomVersions.JETBRAINS_ANNOTATIONS` reference). Repository URLs and dep formats live in `util/Constants.java#Repositories`.
- **Phase 5–6** (game artifacts, run configs) — *no predecessor coverage*. Predecessor delegates these areas to Loom. Allay owns them per SPEC §5.15–§5.16.
- **Phase 7** — `configuration/ConstantsConfigurator.java`: `StringBuilder`-based source generation with primitive-type switch, `Variant` enum emission with `toString` returning the id field. `util/Util.java#toUpperSnakeCase` is directly portable.
- **Phase 8** — `task/ProcessAnnotationsTask.java`: ASM scanner pattern.
- **Phase 9** — `task/PopulateModResourcesTask.java` and `service/resources/*`: lang merging, FMJ patching, mixin config emission. `util/Util.java#processGroovyTemplate` / `replacePatchWithWildcard` / `detectLineSeparator` are utility helpers.
- **Phase 10** — `task/VariantJarsTask.java`: ASM rewrite of `Constants.ACTIVE_VARIANT`, FMJ name/description tweaks, manifest attribute patching.
- **Phase 11** — `configuration/TaskConfigurator.java#configureShadowJarTask`: relocation rules + the `relocateJsonResources` `doLast` that opens the JAR as a zip filesystem to rewrite mixin/FMJ text content. ⚠ Predecessor compiles RoundaLib *sources* alongside the consumer (`task.getConfigurations().empty()`); Allay's spec mandates *binary-JAR* consumption, so that part doesn't transfer.
- **Phase 12** — `task/PrepareDevWorldTask.java`.
- **Phase 13** — `task/UpdateInterfaceInjectionsTask.java`: source-file regex scanner.
- **Phase 14** — `configuration/PublishingConfigurator.java`, plus the predecessor's own `build.gradle.kts` for the multiple-publication setup pattern (release / snapshot / api / marker).
- **Phase 15** (mod hosting platform publishing) — *no predecessor coverage*. Modrinth/CurseForge integration is new in Allay.

---

## Out-of-scope (do not implement)

Per `SPEC.md` §1.2 and §"Target game version", these are explicitly forbidden in a 26.1+ implementation. Re-introducing any of them is a regression:

- Mappings selection / deobfuscation / remapping of any kind.
- `remapJar`, `remapSourcesJar`, `genSourcesWithVineflower`, or any name-translation task.
- `:mappings` / `:intermediary` classifiers in any publication.
- Per-mappings-namespace caches.
- Multi-loader cross-compilation in a single Gradle project (multi-loader is supported, but as multi-subproject builds with one Allay subproject per loader — not as a single-source-tree cross-compile).
- Support for Minecraft versions older than 26.1.

## Roadmap (informational only — not part of v1, §11)

- Richer dev-world setup: narrator, world creation, recipe unlock.
- Cross-loader mod library integration (a library architecture where one source tree builds against multiple loaders without a multi-subproject layout).
- **Quilt-only consumer validation (stretch).** Quilt is largely Fabric-compatible (forked from Fabric Loader, same SpongePowered Mixin platform, similar entrypoint conventions). `LoaderProfile.QUILT` carries documented values (Maven repo `https://maven.quiltmc.org/repository/release/`, `org.quiltmc:quilt-loader` launcher coordinate, `quilt.mod.json` manifest path, `quilt_loader.injected_interfaces` injection key, the `qsl_version` add-on hook, and the Fabric harness for testing), but no Quilt-only consumer has been driven through the suite yet — most Fabric mods build on Quilt unmodified, so explicit Quilt support is only valuable when a Fabric-specific dependency or behavior conflicts.
- **In-house TOML reader/writer.** Phase 9 ships with `night-config` as the TOML library for NeoForge/Forge manifest patching. That's the right initial choice: it's the same parser those loaders use to consume `mods.toml`, so we never write a TOML file the loader would reject. Long-term, an in-house TOML reader/writer narrowly tailored to Allay's needs (only the manifest schema we actually emit; format-preserving round-trip; comment passthrough on patch) would let us drop the external dep, tighten the round-trip behavior, and avoid coupling our manifest patcher to night-config's API quirks. Not blocking — the night-config-based path is fine indefinitely and the swap is a localized change behind the `ManifestPatcher` interface.
