# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Workflow rule: commit locally after every completed step — never push

After completing a discrete unit of work (a `TASKS.md` checkbox, a bug fix, a refactor, a doc change), immediately:

1. Stage the relevant files explicitly by name (never `git add -A`/`.`).
2. Commit with a message that explains *why*, including the `Co-Authored-By` trailer.

This is the **default and standing expectation** — don't wait to be asked. Completing the work and reporting *without* committing leaves the maintainer's history in an unreviewable state and forces them to re-derive what's stageable. Treat staging + committing as part of "finishing the task", on the same level as running the tests. The general "only commit when the user asks" default that lives in Claude Code's system instructions is **overridden** by this file for everything in this repo.

**Do not run `git push`.** The maintainer reviews each commit before it goes to `origin/main`; pushing is their step, not Claude's. Leave commits stacked locally and report what landed; if you think the maintainer would benefit from pushing now, say so in your reply rather than running the command yourself.

Granular commits over batching, even for small intermediate changes. The standing safety rules still apply: do not skip hooks, do not commit anything that looks like a secret. If a commit fails, fix the root cause rather than bypassing it, and ask before doing anything destructive.

## Predecessor reference: `../roundalib-gradle`

A working predecessor lives at `../roundalib-gradle`. It implements much of what `SPEC.md` describes, but predates the "no upstream toolchain" architectural commitment — it applies and depends on Fabric Loom for game-artifact resolution, run configs, and the Minecraft dependency wiring. (Note: per SPEC §1.1, "no upstream toolchain" forbids depending on Loom / ForgeGradle / ModDevGradle as Gradle plugins; it does NOT forbid implementing the functionality those plugins provide. Allay re-implements everything they do — including loader source-patch application, dev-mode classpath layering, etc. — directly. See SPEC §5.20 for the runtime-side patch pipeline that NeoForge / Forge dev runs require.)

**Worth copying** (architecture, patterns, utilities):
- DSL extension shapes and the configurator-chain layout.
- Constants source-generation logic (`configuration/ConstantsConfigurator.java`). The predecessor's `Variant` enum emission is not copied — Allay retired the variants feature (AL-004).
- Annotation-scanner architecture (`task/ProcessAnnotationsTask.java`).
- Resource population — lang merge, FMJ patch, mixin config emission (`task/PopulateModResourcesTask.java`, `service/resources/*`).
- Shadow-jar relocation including the `relocateJsonResources` `doLast` that opens the JAR as a zip filesystem to rewrite mixin/FMJ text content (`configuration/TaskConfigurator.java#configureShadowJarTask`).
- Util utilities: `toUpperSnakeCase`, `processGroovyTemplate`, `replacePatchWithWildcard`, `detectLineSeparator`, `namespaceToPath`/`pathToNamespace`, `afterSuccessfulEvaluate`.
- Repository URLs: Roundaround Maven `https://maven.rnda.dev/releases/`, ModMenu Maven `https://maven.terraformersmc.com/releases/`.
- Dependency-string formats for Fabric API (`+`-aware), ModMenu, DevLogin, Fabric Loader JUnit.

**Do NOT copy**:
- Anything in the Loom layer: `fabric.loom.disableObfuscation`, `LoomGradleExtension`, the Loom `MINECRAFT` configuration, `loom-cache` cleanup, the `LoomVersions.JETBRAINS_ANNOTATIONS` default. `SPEC.md` "Architectural commitments" #1 explicitly forbids the Loom dependency.
- The eager `BuildContext` record-snapshot pattern (loaded at apply time). Allay uses `Provider<T>` chains for configuration-cache friendliness; commitment #2 makes this non-negotiable.
- The four-phase `ProjectConfigurator` interface (`runFirst` / `afterProjectEval` / `afterLoomApply` / `runLast`). Allay's single `apply(Project)` is intentional — afterEvaluate work is opt-in per configurator, not built into the interface.

The workspace-level [`claude-workdir/TASKS.md`](../claude-workdir/TASKS.md) carries the predecessor-file pointers per phase (under "Allay — Predecessor reference per phase"); local [`TASKS.md`](TASKS.md) is a short status snapshot.

## Repository status

This repo is **pre-implementation**. The only substantive file is `SPEC.md` — a 70 KB design contract for the plugin. There is no Gradle wrapper, no `build.gradle.kts`, no source tree, and no tests yet. Treat `SPEC.md` as the source of truth: any implementation work should be checked against it, and any design question is answered by reading the relevant section there before guessing.

When asked to "build", "test", or "run" anything, first verify the corresponding scaffolding now exists — don't fabricate Gradle commands against a tree that doesn't have them.

## What Allay is

Allay is a Gradle plugin (`me.roundaround.allay`, group `me.roundaround`) for Minecraft mod development, targeting **Minecraft 26.1+ only**. It bundles project bootstrapping, annotation-driven mod metadata, build-time constants, library bundling, Maven + Modrinth + CurseForge publishing, and dev-loop ergonomics.

## Two architectural rules that override almost everything else

These are stated in `SPEC.md` §"Architectural commitments" and recur throughout. Violating either is a regression:

1. **No upstream mod-toolchain plugin.** Allay applies only stock Gradle plugins (`java-library`, `maven-publish`) plus a shading plugin. Game-artifact resolution from Mojang, asset/native provisioning, and run-config generation are all owned by Allay itself (see SPEC §5.15 and §5.16). Do not introduce a Loom/equivalent dependency.
2. **All work happens in tasks; configuration time only registers them.** Every operation that produces files, opens JARs, downloads, or reads inputs must be a Gradle task with explicit `@Input`/`@InputFiles`/`@OutputDirectory`/`@OutputFile` declarations. Configuration time only registers tasks, wires dependencies, and sets up lazy `Provider`s. The plugin must remain compatible with `--configuration-cache` by construction. No `afterEvaluate`-time JAR opening, no eager dependency resolution, no template substitution at extraction time.

## Consequences of targeting Minecraft 26.1+

26.1+ ships non-obfuscated names with official mappings, so an entire layer is deliberately absent and must stay absent in any 26.1+ implementation:

- No mappings configuration (no Yarn/intermediary/Mojmap selector, no mappings property, no mappings dependency).
- No deobfuscation step. Source code, mixin targets, and reflection use real Mojang names.
- No `remapJar`/`remapSourcesJar` task — the compiled JAR is the published JAR.
- No `:mappings`/`:intermediary` classifier in any publication.
- No per-mappings-namespace caches.

If you find yourself adding any of those, stop — the spec explicitly forbids them.

## Internal decomposition (configurators)

The plugin is organized into independent **configurators**, each with a single `apply(Project)` hook that only registers things. SPEC.md §2.2 lists the current set: `CorePluginsConfigurator`, `ExtensionsConfigurator`, `CompilationConfigurator`, `GameArtifactConfigurator`, `RunConfigConfigurator`, `TaskConfigurator`, `PublishingConfigurator`, `ConstantsConfigurator`, `LibraryBundleConfigurator`. A re-implementation is not required to keep this exact split, but it must keep configurators free of I/O and configuration-time JAR opening.

## Library bundling has subtle non-obvious behavior

Libraries the consumer bundles via the `libBundle` configuration are **never extracted into the consumer's source set**. Each one is resolved as a binary JAR and transformed at JAR-assembly time, with per-library identity derived from the resolved `(group, artifactId)` (so multiple libraries can share `libBundle` without configuration):

- Shadow relocates `{libGroup}.{libId}.*` → `{groupId}.{modId}.{libId}.*` (per-consumer privacy).
- Resource paths `assets/{libId}/` → `assets/{modId}/`.
- Lang files merged into the consumer's lang at `populateModResources` time; library originals excluded from Shadow output.
- Library mixin configs renamed with a `{modId}.` prefix and their `package` field rewritten.
- Library `fabric.mod.json` excluded — the consumer's FMJ is canonical.
- A generated `{libGroup}.{libId}.gen.BundleInfo` class injects consumer mod identity into the library namespace so the relocation rule rewrites both library code and the contract together.

`configureForLibrary()` flips the project into "this project *is* the library" mode, which disables `populateModResources`, constants generation, and the relocating shadow JAR.

## Mod hosting platform publishing has three independent workflows

SPEC.md §5.14 — these are independently invocable and have their own variants/caching:

1. `publishToModrinth` / `publishToCurseForge` — initial upload of a new version's artifacts.
2. `updateCompatibility` — retroactively patches an *already-published* version's `game_versions` list. Accepts `--add-version`, `--remove-version`, `--replace`, `--version`, `--platform`. Does not depend on `assemble`.
3. `updateDescription` — refreshes project page body from `release.descriptionFile`. Does not depend on `assemble`.

`publishMod` chains 1 + 3. Workflow 2 is intentionally separate because it targets prior releases.

CurseForge's public API has historically been narrower than Modrinth's. The plugin's contract: all three workflows must succeed against Modrinth; CurseForge operations are best-effort and must emit actionable warnings (with project URL and the data to paste) rather than failing the build when the API can't do something.

Published-version IDs are cached at `{cache}/release/published-versions.json` keyed by `{platform}:{fullVersion}`.

## Mixin environment auto-detection

For each `@Mixin` class, `processAnnotations` walks compiled bytecode (ASM, *not* the JVM annotation processor API) across three corpora: project classes, the named game JAR (only target classes that mixins reference), and bundled library JARs.

Environment resolution order:
1. `@MixinEnv` override on the mixin class wins.
2. Otherwise look up loader `@Environment` on each target class. All targets agree → that environment. Targets disagree, or any has none → `mixins` (common).

Output is serialized to `build/allay/annotations/out.txt` so `populateModResources` can be cacheable separately.

## Interface injection chicken-and-egg

`updateInterfaceInjections` (SPEC.md §5.13) is a developer-invoked task that scans **source files** with regex (not bytecode) for `@InjectedInterface` and `@Mixin(...)` and writes `loom:injected_interfaces` into the source `fabric.mod.json`. It exists because compilation needs the patched game JAR, but the patch is declared in the manifest, which is otherwise generated post-compilation. The task also invalidates the patched-game-JAR cache.

## Property surface

Required properties live in `gradle.properties`: `group_id`, `mod_id`, `mod_version`, `minecraft_version`, `loader_version`. Missing required properties must fail with a clear message. Optional properties (full list in SPEC.md §3.2) include `java_version` (default 25), `fabric_version`, `mod_menu_version`, `dev_login_version`, `init_loader_testing`, plus credentials (`selfHostedMavenUser`/`Pass`, `modrinth_token`, `curseforge_token`).

Project version is always `{mod_version}+{minecraft_version}`.

## Filesystem conventions worth remembering

- `{projectDir}/run/` — dev working directory (`prepareDevWorld`, `test`, `runClient`, `runServer`).
- `{buildDir}/generated/sources/java/` — `Constants.java` / `BundleInfo.java`. Wired into the main source set via `srcDir(taskProvider)`, never written at config time.
- `{buildDir}/allay/annotations/out.txt` — `processAnnotations` output.
- `{buildDir}/allay/resources/` — `populateModResources` output, folded into `processResources` with INCLUDE duplicate strategy.
- `{gameCache}` — per-Gradle-user-home shared game artifact cache (`{gradleUserHome}/caches/allay/game/`).
- `{cache}` — per-project Allay cache (`{projectDir}/.gradle/allay/`).

## Manifest attributes the plugin owns

- `Allay-Plugin-Version` on `jar` and `shadowJar`.
