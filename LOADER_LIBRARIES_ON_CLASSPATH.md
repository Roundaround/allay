# Allay-applied projects can't compile against loader internals or game libraries

**Discovered:** 2026-05-04, during Trove Phase 2.2 (`core` module port).
**Reproduces in:** Allay's own `examples/sample-consumer` (every `@Mixin`
import fails to resolve). Trove's `core/fabric` *and* `core/neoforge` both
fail at `compileJava` for the same root cause on different sides.
**Blocks:** any Allay consumer whose code imports loader-internal APIs
(`org.spongepowered.asm.mixin.*`, `net.fabricmc.fabric.api.*`,
`net.neoforged.fml.*`, `net.neoforged.bus.*`, `net.neoforged.neoforge.client.event.*`)
or game-bundled libraries (`org.apache.logging.log4j.*`).

This is a single bug with two halves — Fabric's classpath omits the loader's
own bundled libraries; NeoForge's classpath picks the wrong Gradle variant
and gets only the universal jar without FML or the bus.

---

## Issue

`CompilationConfigurator#addConditionalDependencies` adds the loader
launcher artifact as `implementation`:

```java
// plugin/src/main/java/me/roundaround/allay/config/CompilationConfigurator.java
dependencies.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME,
        activeLoader.launcherCoordinate(properties.loaderVersion.get()));
```

…and `GameArtifactConfigurator` wires the Mojang client jar onto a custom
`minecraft` configuration that `compileOnly` extends from. The combined
compileClasspath therefore is:

| Source | Coverage |
|---|---|
| `org.jetbrains:annotations` | ✅ JetBrains nullability |
| Mojang `client.jar` | ✅ `net.minecraft.*`, `com.mojang.*` |
| Loader launcher artifact | ⚠ partial — see below |

Empirically, on Trove's `core/fabric` build:

```
$ ./gradlew :modules:core:fabric:compileJava
> Configure project :modules:core:fabric
…
ServerPacksSourceMixin.java:6: error: package org.spongepowered.asm.mixin does not exist
LoggerOutputStream.java:3:    error: package org.apache.logging.log4j does not exist
FabricPathAccessor.java:4:    error: package net.fabricmc.fabric.api.event.lifecycle.v1 does not exist
```

…and on `core/neoforge`:

```
$ ./gradlew :modules:core:neoforge:compileJava
…
TroveNeoForgeMod.java:11: error: package net.neoforged.fml.common does not exist
TroveNeoForgeMod.java:13: error: package net.neoforged.fml.loading does not exist
NeoForgePathAccessor.java:5: error: package net.neoforged.fml.loading does not exist
LoggerOutputStream.java:3:  error: package org.apache.logging.log4j does not exist
```

`org.jetbrains:annotations` resolves; `org.spongepowered.asm.mixin` /
`net.neoforged.fml.*` / `org.apache.logging.log4j` do not.

## Why each side fails

### Fabric — bundled libraries listed in `fabric-installer.json`

`fabric-loader-0.16.0.pom` is a stub: `<packaging>pom</packaging>` with
**no `<dependencies>` element**. Fabric ships its compile-time library
list inside the loader jar at `fabric-installer.json`:

```json
{
    "version": 2,
    "min_java_version": 8,
    "libraries": {
        "client": [],
        "common": [
            { "name": "org.ow2.asm:asm:9.6", "url": "https://maven.fabricmc.net/", … },
            { "name": "org.ow2.asm:asm-analysis:9.6", "url": "https://maven.fabricmc.net/", … },
            { "name": "org.ow2.asm:asm-commons:9.6", "url": "https://maven.fabricmc.net/", … },
            { "name": "org.ow2.asm:asm-tree:9.6", "url": "https://maven.fabricmc.net/", … },
            { "name": "org.ow2.asm:asm-util:9.6", "url": "https://maven.fabricmc.net/", … },
            { "name": "net.fabricmc:sponge-mixin:0.15.0+mixin.0.8.7", "url": "https://maven.fabricmc.net/", … },
            …
        ]
    }
}
```

`net.fabricmc:sponge-mixin` is the artifact that provides
`org.spongepowered.asm.mixin.Mixin` and friends. Loom reads this file at
configuration time; Allay does not. With Allay there is no Maven coordinate
that pulls sponge-mixin transitively, so `@Mixin`-using code can't compile.

### NeoForge — wrong Gradle variant selected

`net.neoforged:neoforge:26.1.2.41-beta` publishes Gradle module metadata
with a half-dozen variants. Gradle's default attribute matching for a
plain `java-library` consumer picks `universalJar`:

```
$ jar tf neoforge-26.1.2.41-beta-universal.jar | sed -E 's|^([^/]+/[^/]+).*|\1|' | sort -u
net/neoforged
```

Only `net.neoforged.neoforge.*` (NeoForge's helper APIs).
**No `net.neoforged.fml.*`. No `net.neoforged.bus.*`. No `org.spongepowered.asm.*`.**

The variants that do carry the loader internals are `modDevApiElements`
(20 deps including `sponge-mixin`, `fancymodloader`, `bus`, ASM,
`terminalconsoleappender`) and `modDevRuntimeElements`. ModDevGradle
selects them by setting Gradle attributes the consumer's
`compileClasspath` then matches; Allay does not, so the consumer's
compile gets the universal jar and nothing else.

### log4j — common to both

Mojang's MC `client.jar` is slim. Library jars (log4j, slf4j, Brigadier,
DataFixerUpper, …) live alongside the client jar in Mojang's launcher
metadata's `libraries` array. Allay's `GameArtifactConfigurator` already
fetches the version manifest and resolves library URLs (it has a
`ResolveGameLibrariesTask`) but only feeds the result into
`ExtractNativesTask`. The non-native libraries are downloaded but never
exposed to compile.

So even ignoring the loader axis, any Trove module that uses log4j (which
Mojang's own code transitively requires) can't compile against the
Mojang jar alone.

## Recommended fix

Three independent wirings, each on the `compileOnly` (or `minecraft`)
configuration the consumer's `compileClasspath` already extends from:

### 1. Mojang library set

Allay already resolves the version manifest's `libraries` array. Extend
`ResolveGameLibrariesTask` (or an adjacent task) to emit a list of Maven
coordinates and add them to the `minecraft` configuration alongside the
client jar:

```java
// GameArtifactConfigurator (sketch)
project.afterEvaluate(p -> {
    p.getConfigurations().getByName("compileOnly").extendsFrom(minecraft);
    p.getDependencies().add("minecraft",
            p.files(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile)));

    // NEW: also add Mojang's library set as Maven deps so log4j et al.
    // are on compileClasspath. The version manifest's "libraries" entries
    // are already resolved; thread the list through.
    Provider<List<String>> libraryCoordinates = resolveLibraries
            .flatMap(ResolveGameLibrariesTask::getMavenCoordinates);
    libraryCoordinates.get().forEach(coord ->
            p.getDependencies().add("minecraft", coord));
});
```

(Mojang publishes most of these on `https://libraries.minecraft.net/`,
which Allay would need to register as a project repo with an exclusive
content filter restricted to the Mojang library groups — same discipline
as the `org.jetbrains` filter from `JETBRAINS_ANNOTATIONS_RESOLUTION.md`.)

### 2. Fabric loader libraries (when `loader=fabric`)

Read `fabric-installer.json` from the resolved fabric-loader jar at
configuration time, then declare each entry as a Maven dep. A
`ValueSource` that opens the jar and parses the manifest is the
configuration-cache-friendly shape:

```java
public abstract class FabricInstallerLibrariesValueSource
        implements ValueSource<List<String>, Params> {
    public interface Params extends ValueSourceParameters {
        RegularFileProperty getFabricLoaderJar();
    }

    @Override public List<String> obtain() {
        try (JarFile jar = new JarFile(getParameters().getFabricLoaderJar().getAsFile().get())) {
            ZipEntry entry = jar.getEntry("fabric-installer.json");
            if (entry == null) return List.of();
            try (InputStream in = jar.getInputStream(entry)) {
                JsonObject root = JsonParser.parseReader(new InputStreamReader(in)).getAsJsonObject();
                JsonObject libs = root.getAsJsonObject("libraries");
                List<String> coords = new ArrayList<>();
                for (String section : List.of("common", "client")) {
                    JsonArray arr = libs.getAsJsonArray(section);
                    if (arr != null) for (JsonElement e : arr) {
                        coords.add(e.getAsJsonObject().get("name").getAsString());
                    }
                }
                return coords;
            }
        } catch (IOException e) {
            return List.of();
        }
    }
}
```

(maven.fabricmc.net is already a registered repo, so coordinates resolve
without further changes.)

### 3. NeoForge variant selection (when `loader=neoforge`)

Switch from a plain dependency declaration to attribute-based variant
selection so the consumer compileClasspath sees `modDevApiElements`
(java-api category, 20 deps) instead of `universalJar` (no deps):

```java
DependencyHandler deps = project.getDependencies();
ModuleDependency neoforge = (ModuleDependency) deps.create(
        activeLoader.launcherCoordinate(properties.loaderVersion.get()));
neoforge.attributes(attrs -> {
    attrs.attribute(Category.CATEGORY_ATTRIBUTE,
            project.getObjects().named(Category.class, Category.LIBRARY));
    attrs.attribute(Usage.USAGE_ATTRIBUTE,
            project.getObjects().named(Usage.class, Usage.JAVA_API));
    // Match ModDevGradle's selection of modDevApiElements
});
deps.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME, neoforge);
```

The exact attribute set matching `modDevApiElements` needs to be derived
from the published module — verify with
`./gradlew dependencyInsight --dependency net.neoforged:neoforge` after
each wiring change.

## Out of scope

- Mappings, deobfuscation, remapping (SPEC §1.2 explicitly excludes).
- Hot-loading / dev-time class transformation. The fix targets compile
  classpath only; runtime classpath for `runClient` / `runServer` may
  need a separate sweep, but a clean compile is the first acceptance bar.
- Sources jar attachment for IDE navigation. Each Maven coord brings its
  own sources via standard Gradle resolution.

## Test coverage to add

`plugin/src/functionalTest/java/...`:

1. **Mojang library on classpath** — fixture project imports
   `org.apache.logging.log4j.LogManager`; `compileJava` succeeds.
2. **Fabric mixin on classpath** — `loader=fabric`, fixture imports
   `org.spongepowered.asm.mixin.Mixin`; `compileJava` succeeds.
3. **NeoForge FML on classpath** — `loader=neoforge`, fixture imports
   `net.neoforged.fml.common.Mod` and `net.neoforged.bus.api.IEventBus`;
   `compileJava` succeeds.
4. **Reproducibility** — under `--offline` after a single warm cache,
   none of the above hit the network.
5. **CC invariance** — second build with no source change is a CC hit.

## Forward reference

After this lands, Trove's Phase 2.2 unblocks both axes — `core/fabric`
and `core/neoforge` compile against the loader internals they reference
and the log4j logger they instantiate. No Trove-side source change
needed; the gap is entirely in Allay's classpath wiring.
