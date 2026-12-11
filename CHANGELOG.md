# Changelog

Allay is pre-1.0: a minor release may still change the DSL, the property set or the task surface.

## 0.1.13 — 2026-12-11

- Client game-test runs on 26.3 and later open the game window without focusing it, on NeoForge's loading window too. `-Pallay.gametest.handsOff=false` turns this off and tells `trove-gametest` to take the real mouse and keyboard again.
- On Forge, the relocated game-test jar's manifest lists its mixin configs, so a game-test library's own mixins load. Forge reads them nowhere else.

## 0.1.12 — 2026-12-11

- `populateModResources` clears its output before regenerating it. Deleting a mod's classtweaker used to leave the translated `META-INF/accesstransformer.cfg` and its manifest entry in NeoForge and Forge builds until a `clean`.
- `runServerGameTests` starts its dedicated server on a free port instead of 25565, and `runIntegrationTests` picks a free port for its server and points the client at it. Game tests in two builds at once no longer fail with "Address already in use".

## 0.1.11 — 2026-12-10

- Minecraft 26.4 works on all three loaders without changes, and the CI compatibility canary covers it.
- Gradle client runs on NeoForge and Forge pass `-Dfml.production=false`, as the IDE run configs already did, so a mod that reads it can tell a dev run. Fabric runs already passed `-Dfabric.development=true`.
- `genPatchedGameSources` reads only the source folders you write, not ones another task generates, so `allaySetup build` runs in one invocation. In a multi-loader project, Gradle's task validation used to stop the build.

## 0.1.10 — 2026-12-04

- `requiredSide` says which side of a multiplayer connection needs the mod: `"both"` (the default), `"server"` or `"client"`. On Forge it is written as the mod's `displayTest` (`IGNORE_SERVER_VERSION` or `IGNORE_ALL_VERSION`), so the server list no longer flags a server-only mod missing from the client, or a client-only mod missing from the server. An authored `displayTest` wins; NeoForge and Fabric have no such check.
- `extractNatives` leaves native files that are already in place alone, so a dev client launches while another game of the same Minecraft version has them loaded. On Windows the rewrite failed with `AccessDeniedException`.

## 0.1.9 — 2026-12-01

- `-Pallay.mcp` arms the MCP bridge in Trove's game-test harness for `runClient` and `runClientAuthenticated` (and, on request, `runClientGameTests`), so an agent such as Claude Code can drive a running dev client. Settings live in `gametest { mcp { port, allowRemoteServers } }`. Needs `trove-{loader}-gametest` 1.8.0 or later.
- `gametestShadowJar` merges every `META-INF/services` file; before, a bundled library's service registrations were dropped before they could be merged.

## 0.1.8 — 2026-12-01

- Consumer Maven POMs carry the mod's name, description, URL, license, authors, SCM and issue tracker, taken from the `allay { }` fields that already fill the loader manifests. Unset fields are left out.
- Allay's own POM points at its GitHub repository.

## 0.1.7 — 2026-12-01

- NeoForge and Forge projects compile against the loader's patched classes wherever the loader changes a class's API, so members the loader adds are visible to javac.
- The `maven` publication and `publishLocal` no longer need credentials; only the release repository and `publishRelease` do.
- Fabric runs carry exactly one Minecraft jar; `runServer` no longer had the client jar on its classpath behind `server.jar`.
- Fabric dev launches keep the vanilla JVM arguments. 26.3's shader compiler crashed without `-XX:StackShadowPages=32`.
- Fabric game-test launches no longer warn about a missing vanilla jar.

## 0.1.6 — 2026-09-20

- `allayResolveVersions` stays reachable when the committed lockfile predates a loader's release for the targeted Minecraft version.

## 0.1.5 — 2026-09-18

- `patchGameJarForInjection` copies the game jar as-is when there is nothing to patch, instead of re-compressing all of Minecraft.

## 0.1.4 — 2026-09-18

- Game-test runs share a build-wide lock, so a multi-loader `runServerGameTests` runs the loaders one at a time instead of fighting over port 25565.

## 0.1.3 — 2026-09-18

- `gradle/allay-versions.json` lockfile: `latest` resolves from the committed lockfile first, then the per-user cache. `allayResolveVersions` writes both.

## 0.1.2 — 2026-09-18

- `allay_plugin_maven_local` defaults to `false`.
- The release-Maven properties are renamed from `selfHostedMaven*` to `releaseMaven*`.

## 0.1.1 — 2026-09-18

- A project whose versions aren't resolved yet still registers `libBundle`, the `gametest` source set and `prepareDevWorld`, so build scripts that reference them configure and `allayResolveVersions` can run.

## 0.1.0 — 2026-09-18

First release.
