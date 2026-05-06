# Bug: NeoForge `runClient` uses the wrong main class for 26.1+ and ignores the userdev `config.json` `runs.*` block (JVM args, system properties, templated program args)

## Summary

Two compounding problems make `:neoforge:runClient` unrunnable for NeoForge 26.1+:

1. **Wrong main class.** `LoaderProfile.NEOFORGE.clientMainClass()` returns `cpw.mods.bootstraplauncher.BootstrapLauncher`. NeoForge's published userdev `config.json` for `26.1.2.41-beta` declares `runs.client.main = net.neoforged.fml.startup.Client`. NeoForge 26.1 replaced the bootstrap-launcher entry point with a direct FML startup class — `BootstrapLauncher` isn't on `runtimeClasspath` anymore (and isn't even pulled by any of the userdev `libraries` entries), which is why the JVM fails immediately:
   ```
   Error: Could not find or load main class cpw.mods.bootstraplauncher.BootstrapLauncher
   Caused by: java.lang.ClassNotFoundException: cpw.mods.bootstraplauncher.BootstrapLauncher
   ```
2. **`runs.client` config is ignored.** Even with the correct main class, the userdev config specifies JVM arguments, system properties, and templated program-arg substitutions that the loader needs in order to start. `LoaderUserdevLibrariesValueSource` only reads the top-level `libraries` array; the `runs.client` block is dropped on the floor. Without it: missing `--add-opens` / `--add-exports` / `--enable-native-access`, missing `java.net.preferIPv6Addresses=system`, missing the `{asset_index}` / `{assets_root}` / `{source_roots}` substitutions that the args list literally contains as strings. The current `RunConfigConfigurator` instead hand-rolls a fixed set of program args (`--gameDir`, `--assetIndex`, …) using the older Mojang-MainCraft-style argument shape, with `--launchTarget neoforgeclientdev` prepended — none of which `net.neoforged.fml.startup.Client` accepts.

The same shape applies to Forge (the `LoaderProfile.FORGE` clientMainClass is also `BootstrapLauncher`), though I haven't independently verified Forge 26.1's userdev config.

## Reproduction

Multi-loader umbrella build with all the prior fixes in place (API-variant resolution, Mojang library Maven, the workaround for `com.mojang:logging` if not yet committed):

```
$ ./gradlew :neoforge:runClient

> Task :neoforge:runClient FAILED
Error: Could not find or load main class cpw.mods.bootstraplauncher.BootstrapLauncher
Caused by: java.lang.ClassNotFoundException: cpw.mods.bootstraplauncher.BootstrapLauncher

* What went wrong:
Execution failed for task ':neoforge:runClient'.
> Process 'command 'C:\Program Files\Eclipse Adoptium\jdk-25.0.2.10-hotspot\bin\java.exe'' finished with non-zero exit value 1
```

`runtimeClasspath` for `:neoforge` resolves cleanly (47-ish entries: the universalJar, FML, sponge-mixin, the access-transformer parser, log4j, lwjgl, guava, etc.) — none of them is `cpw.mods:bootstraplauncher`, `cpw.mods:modlauncher`, or `cpw.mods:securejarhandler`. Confirmed via:
```
$ ./gradlew :neoforge:dependencies --configuration runtimeClasspath | grep -iE "bootstrap|cpw\.mods|modlauncher|securejarhandler"
(no matches)
```

## Ground truth: NeoForge `26.1.2.41-beta` userdev `config.json`

Extracted from `net.neoforged:neoforge:26.1.2.41-beta:userdev@jar` (the same artifact `addNeoForgeForgeUserdevLibraries` already resolves):

```json
{
  "spec": 2,
  "libraries": [
    "net.neoforged.fancymodloader:earlydisplay:11.0.13",
    "net.neoforged.fancymodloader:loader:11.0.13",
    "net.neoforged:accesstransformers:11.0.2",
    "org.ow2.asm:asm-commons:9.9.1",
    "net.neoforged:mergetool:2.0.7:api",
    …
    "com.mojang:logging:1.6.11",
    "net.fabricmc:sponge-mixin:0.17.3+mixin.0.8.7",
    …
  ],
  "runs": {
    "client": {
      "singleInstance": true,
      "main": "net.neoforged.fml.startup.Client",
      "args": [
        "--version",
        "26.1.2.41-beta",
        "--assetIndex",
        "{asset_index}",
        "--assetsDir",
        "{assets_root}"
      ],
      "jvmArgs": [
        "--sun-misc-unsafe-memory-access=allow",
        "--enable-native-access=ALL-UNNAMED",
        "--add-opens",
        "java.base/java.lang.invoke=ALL-UNNAMED",
        "--add-exports",
        "jdk.naming.dns/com.sun.jndi.dns=java.naming"
      ],
      "client": true,
      "server": false,
      "env": {
        "MOD_CLASSES": "{source_roots}"
      },
      "props": {
        "java.net.preferIPv6Addresses": "system",
        "neoforge.enableGameTest": "true"
      }
    },
    "clientData": { "main": "net.neoforged.fml.startup.DataClient", … },
    "server":      { … }
  }
}
```

Two things stand out:

- `runs.client.main` is `net.neoforged.fml.startup.Client`, which lives in `net.neoforged.fancymodloader:loader:11.0.13` — already on `runtimeClasspath` because `addNeoForgeForgeUserdevLibraries` declared it. The fix to step 1 doesn't require any new dependencies; it just needs the right string in `LoaderProfile`.
- The args list contains literal `{asset_index}` / `{assets_root}` placeholder strings. NeoForge's expectation is that the dev-time runner substitutes these from the build context (the version manifest's `assetIndex.id` and the assets root path Allay's `fetchAssets` already produces). The same goes for `MOD_CLASSES = {source_roots}` — ModDevGradle expands this to the comma-separated list of `classes/java/main` + `resources/main` directories.

## Root cause

`LoaderProfile.java`:
```java
NEOFORGE(
    …,
    "cpw.mods.bootstraplauncher.BootstrapLauncher",   // clientMainClass
    "cpw.mods.bootstraplauncher.BootstrapLauncher",   // serverMainClass
    …
)
```
encodes the pre-26.1 entry point. NeoForge 21+ (which became 26.1+) moved the entry point to `net.neoforged.fml.startup.Client` / `Server`. (The `BootstrapLauncher` chain is still used internally — `fml.startup.Client` does the modular-layer dance itself — but it's no longer the JVM main.)

`LoaderUserdevLibrariesValueSource` reads the top-level `libraries` array from `config.json` and ignores everything else. The `runs.{client,server,clientData,serverData}.main`, `args`, `jvmArgs`, `env`, `props` blocks are all the per-run-type configuration that ModDevGradle / ForgeGradle translate into the IDE / Gradle run configurations. None of that survives Allay's translation.

`RunConfigConfigurator.register("runClient", …)` instead hand-rolls a fixed argument set:
```java
task.args(
        "--gameDir", runDir.getAbsolutePath(),
        "--assetIndex", version,
        "--username", "Player",
        "--accessToken", "0",
        "--versionType", "release",
        "--version", version);
task.getArgumentProviders().add(new AssetsDirArg(assetsDir));
```
prefixed with `--launchTarget {clientLaunchTarget}` for FML loaders. That's a Mojang-vanilla-launcher argument set, not a NeoForge `fml.startup.Client` one — that class doesn't accept `--launchTarget`, doesn't accept `--username` / `--accessToken` / `--versionType` (those came from the legacy main launcher), and doesn't expect `--version` to mean what Allay passes (Allay passes the Minecraft version; `fml.startup.Client`'s declared `--version` slot in the userdev config holds the *NeoForge* version, e.g. `26.1.2.41-beta`).

## Suggested fix

Both gaps are filled by reading the same userdev `config.json` Allay already resolves and using its `runs.{type}` block as the source of truth:

1. **Surface `runs.{type}` from the userdev config.** Extend `LoaderUserdevLibrariesValueSource` (or add a sibling `LoaderUserdevRunsValueSource`) to also surface the `runs` block. Each registered run type yields a `RunConfig` carrier with `main`, `args`, `jvmArgs`, `props`, `env`, plus the `client`/`server` filter flags.
2. **Make `LoaderProfile.{clientMainClass, serverMainClass}` a fallback only.** When userdev provides `runs.client.main`, prefer it. The `LoaderProfile` constants stay as a default for projects that don't have a userdev artifact (Fabric still falls through to its compile-time-known main class string, since the userdev path is NeoForge/Forge-only).
3. **Translate `runs.{type}.{args, jvmArgs, props, env}` into `JavaExec`.** For each entry, run `{token}` substitutions against the Allay build context:
   - `{asset_index}` → the asset index ID parsed from version metadata (already available at `FetchAssetIndexTask` output time).
   - `{assets_root}` → the assets-objects directory `FetchAssetsTask` populates.
   - `{source_roots}` → the runtime source roots, joined per platform path separator. For a multi-source-set project this is `{outputDir}/classes/java/main + {outputDir}/resources/main` (and per-variant siblings when variants are configured).
   - `{natives}` (Forge) → the natives dir from `ExtractNativesTask`.
   - `{minecraft_classpath_file}` (Forge) → a generated file containing the runtime classpath (Forge's userdev expects a `-DminecraftClasspath` system prop pointing at a file Gradle writes).
4. **Drop the `--launchTarget` prefix for NeoForge 26.1+.** The new `fml.startup.Client` doesn't accept it. Either gate on userdev spec version (`spec >= 2` ≈ "no `--launchTarget`") or just skip it whenever a userdev `runs.*` block is present. Forge may need to keep the prefix until its userdev moves to the new shape.
5. **Keep `LoaderProfile.developmentJvmArg()`.** Currently NeoForge yields `-Dfml.production=false`; that's still correct and isn't in `runs.client.jvmArgs`.

The token-substitution step is the most involved, but each token resolves to a value Allay already computes for other tasks (asset index, assets root, classes/resources output dirs) — wiring them into a `RunConfigArgsProvider` that's added to the `JavaExec.args` / `jvmArgs` lists keeps the substitution lazy and configuration-cache-friendly.

## Workaround for consumers (degraded but unblocking)

There isn't a clean one this time — the consumer would need to override Allay's `runClient` task to:
1. Set `mainClass.set("net.neoforged.fml.startup.Client")`.
2. Replace the args list with NeoForge's expected shape.
3. Add the JVM args from the userdev config manually.
4. Set the system properties from the userdev config manually.
5. Compute and pass `MOD_CLASSES` env var pointing at `{outputDir}/classes/java/main` + `{outputDir}/resources/main` joined with `;` on Windows / `:` on POSIX.

Roughly:
```kotlin
tasks.named<JavaExec>("runClient") {
    mainClass.set("net.neoforged.fml.startup.Client")
    setArgs(emptyList<Any?>())
    args(
        "--version", "26.1.2.41-beta",   // your NeoForge version
        "--assetIndex", "26.1",
        "--assetsDir", layout.buildDirectory.dir("../.gradle/caches/allay/game/assets/objects").get().asFile.absolutePath,
    )
    jvmArgs(
        "--sun-misc-unsafe-memory-access=allow",
        "--enable-native-access=ALL-UNNAMED",
        "--add-opens", "java.base/java.lang.invoke=ALL-UNNAMED",
        "--add-exports", "jdk.naming.dns/com.sun.jndi.dns=java.naming",
    )
    systemProperty("java.net.preferIPv6Addresses", "system")
    systemProperty("neoforge.enableGameTest", "true")
    val main = sourceSets.main.get().output
    environment(
        "MOD_CLASSES",
        (main.classesDirs.files + main.resourcesDir).joinToString(java.io.File.pathSeparator) { it.absolutePath },
    )
}
```

This is a stopgap for one specific NeoForge version — `--version`, the asset index, and any new userdev-config additions need to be hand-pinned. Not a substitute for Allay reading the userdev config and translating it generically.

## Environment

- Allay: post-API-variant-fix snapshot
- Gradle: `9.2.0`
- NeoForge: `26.1.2.41-beta` (userdev `config.json` `spec: 2`)
- Java: AdoptOpenJDK 25.0.2
- OS: Windows 11

## Related

- `BUG_NEOFORGE_FORGE_API_VARIANT_NOT_RESOLVED.md` — the prerequisite for getting this far at all.
- `BUG_MOJANG_LIBRARIES_MAVEN_NOT_REGISTERED.md` — the prerequisite right before this one. Once the workaround in that report is committed, this is the next wall consumers hit.
- `BUG_PARALLEL_SUBPROJECT_GAME_CACHE_RACE.md` — independent.

`SPEC.md` § "Run configurations produced" claims `BootstrapLauncher` is the NeoForge / Forge main class. That section needs an update once 26.1+'s actual entry point is wired through; the SPEC is currently a step behind the published artifact for at least NeoForge.
