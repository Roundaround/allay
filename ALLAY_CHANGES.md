# Allay changes required for Trove

This document enumerates the changes needed in [Allay](../allay/SPEC.md) to
support the Trove rewrite (see Trove's `SPEC.md`). Trove cannot be consumed
correctly without these changes — Allay's library bundling currently
hardcodes the `me.roundaround:roundalib` identity in five places, and the
loader-axis artifact pattern doesn't exist at all.

These changes are intended to be **backward-compatible**: existing
`roundalib`-based consumers should keep working with no DSL change. The
parameterization adds a new path; the old path remains the default.

---

## 1. Parameterize the library identity

### Today

Allay SPEC §5.4 and §5.9 describe the bundling pipeline in terms of fixed
strings:

| Hardcoded | Where it surfaces |
|---|---|
| `me.roundaround:roundalib` | Maven coordinate prefix for resolved bundle artifacts |
| `me.roundaround.roundalib.*` | Shadow relocation source pattern |
| `me.roundaround.roundalib.gen.BundleInfo` | Generated contract class FQN |
| `roundalibBundle` | Gradle configuration name Shadow consumes |
| `assets/roundalib/` | Resource-path rewrite source for `assets/{modId}/` |

These strings are referenced across the bundling configurator, the
`generateBundleInfo` task, the Shadow `relocate(...)` and `rename(...)` calls,
and the lang/mixin merge logic in `populateModResources`.

### Required change

Introduce a single library-identity object derived from the consumer's DSL
input, then thread it through every place above.

```kotlin
// SPEC §4.1 (extended)
allay {
  library {
    // NEW: defaults to "me.roundaround:roundalib" when unset, preserving today's behavior
    coordinates = "me.roundaround:trove"
    version = "5.0.0"
    modules.set(setOf(TroveModule.CORE, TroveModule.GUI))
  }
}
```

Allay derives, from `coordinates`:

| Derived value | Rule |
|---|---|
| `libGroup` | Substring before the `:` (e.g. `me.roundaround`) |
| `libId` | Substring after the `:` (e.g. `trove`). Used as the package leaf and asset namespace. |
| `libPackagePrefix` | `{libGroup}.{libId}` (e.g. `me.roundaround.trove`) |
| `bundleConfigurationName` | `{libId}Bundle` (e.g. `troveBundle`) |
| `bundleInfoClass` | `{libPackagePrefix}.gen.BundleInfo` |
| `assetNamespace` | `{libId}` → produces `assets/{libId}/` path patterns |

When the DSL doesn't set `coordinates`, the defaults are `me.roundaround:roundalib`,
i.e. exactly today's behavior.

### Implementation notes

- The library identity object should be a `Provider<LibraryIdentity>`-shaped
  value (not a snapshot), so it composes with Allay's configuration-cache
  rules (Allay SPEC "Architectural commitment 2").
- `generateBundleInfo` (Allay SPEC §5.7) reads the FQN from the identity
  provider; the task's `@OutputFile` location moves to
  `{buildDir}/generated/sources/java/{libGroup-as-path}/{libId}/gen/BundleInfo.java`.
- Shadow relocation: `relocate("{libPackagePrefix}", "{groupId}.{modId}.{libId}")`.
- Shadow resource rename: `assets/{libId}/` → `assets/{modId}/`.
- The lang-file source path used by `populateModResources` becomes
  `assets/{libId}/lang/`.
- The library-FMJ exclusion check should match the *library's* manifest paths
  generically (any of `fabric.mod.json` / `META-INF/neoforge.mods.toml` inside
  a JAR resolved on the bundle configuration), not the literal name.

---

## 2. Loader-axis artifact resolution

### Today

Allay resolves library modules as:

```
{libCoordinates}-{moduleId}:{libVersion}+{minecraftVersion}
```

There is one artifact per module. Trove ships one artifact per
`(module, loader)` pair (Trove SPEC §3.3): `trove-fabric-core`,
`trove-neoforge-core`, etc.

### Required change

Add a loader segment to the resolved coordinate. Allay already knows the
consumer's loader (the plugin is one-loader-per-project, Allay SPEC §1.2),
so the segment is implicit at resolution time:

```
{libCoordinates}-{loader}-{moduleId}:{libVersion}+{minecraftVersion}
```

Where `{loader}` is `fabric`, `neoforge`, etc. — whichever loader the
consumer's Allay project is configured for.

### Backwards compatibility

Add a flag on the `library { … }` block:

```kotlin
library {
  perLoader = true   // NEW: false by default
}
```

When `false` (default), Allay uses today's `{libCoordinates}-{moduleId}`
pattern. When `true`, Allay uses `{libCoordinates}-{loader}-{moduleId}`. RoundaLib
consumers leave it unset; Trove consumers set it to `true`.

The two-segment fallback for RoundaLib stays correct because RoundaLib
publishes `me.roundaround:roundalib-{module}`, not a per-loader axis.

---

## 3. Generic `LibModule` representation

### Today

Allay's `LibModule` enum hardcodes RoundaLib's modules (`CORE`, `GUI`,
`CONFIG`, `CONFIG_GUI`, `OBSERVABLES`, `NETWORK`) and embeds the dependency
graph as `LibModule.expandIds()`.

### Required change

Two reasonable shapes; either is acceptable as long as the dependency graph
no longer lives inside Allay:

**Option A — declarative graph in the DSL:**

```kotlin
library {
  modules = setOf("config-gui", "network")
  moduleDependencies = mapOf(
    "config" to setOf("core", "observables"),
    "config-gui" to setOf("config", "gui", "observables"),
  )
}
```

Allay computes the transitive expansion at task time from the supplied map.
RoundaLib's existing graph becomes a default value Allay ships when the user
doesn't supply one (preserving today's behavior).

**Option B — library-side metadata file:**

The library publishes a `trove-modules.json` (or similar) at a known path on
its Maven repo describing its module graph; Allay fetches and caches it.
More work but cleaner for downstream maintainers.

Option A is simpler and matches the existing surface; Option B is more
forward-looking. The Trove SPEC assumes A in §6.2 but doesn't depend on the
choice.

In either case, the **enum** form (`LibModule.CORE`) goes away or becomes a
convenience constant set generated alongside `Constants` for whichever library
is configured. Trove's SPEC §6.2 references `TroveModule.CONFIG_GUI` for
illustration; the actual identifier is whatever Allay's API ends up shaping.

---

## 4. Loader-name detection

### Today

Allay's loader catalog is implicitly Fabric-only in several places (FMJ
filename `fabric.mod.json`, `loom:injected_interfaces` custom key,
`net.fabricmc.loader.impl.launch.knot.KnotClient` main class). The SPEC
already calls out NeoForge as a future re-implementation target (Allay SPEC
§1.2, §6, §10).

### Required change

For Trove to publish a NeoForge axis at all, Allay needs to support NeoForge
end-to-end as a first-class loader. Trove's NeoForge subprojects need:

- NeoForge's manifest format (`META-INF/neoforge.mods.toml`) recognized by
  `populateModResources` and excluded from the bundled-library Shadow output.
- NeoForge's main class catalog entry for `runClient` / `runServer`.
- NeoForge's interface-injection mechanism if one exists at 26.1+, or
  acknowledgement that `updateInterfaceInjections` is a Fabric-only task.
- NeoForge's mixin-config discovery convention (NeoForge ships mixins through
  `mixinConfigs` in `neoforge.mods.toml`, not through a top-level `mixins`
  array).

The library-bundling pipeline doesn't need Trove-specific NeoForge changes —
it needs Allay-level NeoForge support that Trove (and any future NeoForge
mod) consumes. If Allay's NeoForge support is itself in flight, the Trove
NeoForge subproject is gated on it landing.

---

## 5. Summary checklist

- [ ] `library.coordinates` DSL field added (§1).
- [ ] Library identity threaded through bundle config name, relocation, asset
      rewrite, generated `BundleInfo` FQN, lang merge, mixin merge (§1).
- [ ] `library.perLoader` DSL field added; loader segment composed into
      resolved coordinates when set (§2).
- [ ] `LibModule` enum replaced with a declarative dependency graph or a
      library-side metadata file (§3).
- [ ] Existing RoundaLib consumers continue working with unchanged
      `build.gradle.kts` (no breaking change in defaults).
- [ ] NeoForge support — manifest format, main-class catalog, mixin-config
      discovery — landed end-to-end (§4). Likely a separate, larger workstream.

The first three items are required to ship Trove's Fabric axis. The fourth
is required to ship Trove's NeoForge axis. The first axis can be released
independently of the second.
