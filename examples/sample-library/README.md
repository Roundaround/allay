# sample-library

Demonstrates Allay's library mode (SPEC §4.5 / §11f). `configureForLibrary()` flips the project into "this project IS the library" mode, which disables `populateModResources`, `generateConstants`, `generateBundleInfo`, and the relocating shadow JAR. The library publishes a normal `jar` as its primary artifact — consumers bundle it by setting `library_id=com.example:samplelib` + `library_version=…` in [`sample-consumer`](../sample-consumer/)'s `gradle.properties` (AL-002 — was a DSL block).

## Running it

Same shape as the sample-consumer:

```sh
# Publish Allay first.
./gradlew :plugin:publishToMavenLocal

# Then build/publish the library.
gradle -p examples/sample-library publishToMavenLocal --configuration-cache --warning-mode=fail
```

## What it demonstrates

- Required gradle.properties (SPEC §3.1).
- `allay { configureForLibrary() }` flipping every Allay-generated artifact step off.
- An `@InjectedInterface`-annotated interface — library consumers gain it as a structural parent of the game classes their mixins target.
- Library-side annotation toggles (`annotations { ... }` selectively enabling mixin + injected-interface scanning while disabling entrypoints).
- A library-side [`samplelib.classtweaker`](src/main/resources/samplelib.classtweaker) (SPEC §5.17). In library mode the file flows through `processResources` verbatim — no translation at publish time, no manifest field on the library's own `fabric.mod.json` (per SPEC §5.17.6 — declaring it is the consumer's job at bundle time). Allay-aware downstream consumers merge this library's entries into their own class tweaker at bundle time.
