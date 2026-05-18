# sample-consumer-quilt

Quilt-only counterpart to [`sample-consumer/`](../sample-consumer/), added as part of AL-028 to validate Allay's Quilt loader path end-to-end. Exercises:

- [`QuiltManifestPatcher`](../../plugin/src/main/java/me/roundaround/allay/resources/QuiltManifestPatcher.java) — Allay-owned fields on `quilt.mod.json` under `quilt_loader.*` (identity, metadata, entrypoints, mixin, depends, injected_interfaces, access_widener).
- [`QuiltSourceManifestUpdater`](../../plugin/src/main/java/me/roundaround/allay/injections/QuiltSourceManifestUpdater.java) — `updateInterfaceInjections` writing into the source `quilt.mod.json`.
- The Quilt run-config layout from `LoaderProfile.QUILT` (KnotClient/KnotServer entry points, `-Dquilt.development=true` dev marker, no `--launchTarget` bootstrap arg).

## Running it

This is a standalone Gradle build. From the repo root:

```sh
# 1. Publish the in-development Allay plugin to your Maven Local.
./gradlew :plugin:publishToMavenLocal

# 2. Invoke the sample build.
gradle -p examples/sample-consumer-quilt help --configuration-cache --warning-mode=fail
```

`gradle help` verifies the plugin applies cleanly and the manifest-patcher / source-manifest-updater dispatchers route to the Quilt implementations. The full `gradle build` requires a Quilt-loader release that ships a fabric-installer.json equivalent on its compile-time library list; until QuiltMC publishes one for MC 26.1, the build path is best exercised via the upstream unit tests in `plugin/src/test/java/me/roundaround/allay/resources/QuiltManifestPatcherTest.java` and `plugin/src/test/java/me/roundaround/allay/injections/QuiltSourceManifestUpdaterTest.java`.

## What's different from sample-consumer

- `loader=quilt` instead of `fabric`. Allay's `LoaderProfile.QUILT` drives the rest: `quilt.mod.json` source manifest, `quilt_loader.injected_interfaces` for the source-manifest updater, KnotClient/KnotServer launcher, Quilt Maven repo, etc.
- Loader version is pinned explicitly (`loader_version=0.29.2`, current Quilt-loader stable at the time of writing) because the curated `VersionDefaults` table leaves `quilt` null on 26.1 — QuiltMC hasn't published an MC 26.1 loader release yet, and Allay refuses to guess.
- Entrypoint classes don't `implements ModInitializer` — Quilt's native interfaces are under `org.quiltmc.qsl.base.api.entrypoint.*` (QSL) and the Fabric-compatibility interfaces flow in via Quilted Fabric API (QFAPI), neither of which is on this minimal fixture's classpath. The annotation alone is what the scanner pivots on.
- `quilt.mod.json` (instead of `fabric.mod.json`) under `src/main/resources/` carries the consumer-authored fields; Allay's patcher fills in the Allay-owned ones at populate time.
