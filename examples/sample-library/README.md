# sample-library

Demonstrates Allay's library mode. `configureForLibrary()` flips the project into "this project IS the library" mode, which disables `populateModResources`, `generateConstants`, `generateBundleInfo`, and the relocating shadow JAR. The library publishes a normal `jar` as its primary artifact — consumers bundle it by declaring `"libBundle"("com.example:samplelib:…")` in their own `build.gradle.kts`.

## Running it

Same shape as the sample-consumer:

```sh
# Publish Allay first.
./gradlew :plugin:publishToMavenLocal

# Then build/publish the library.
gradle -p examples/sample-library publishToMavenLocal --configuration-cache --warning-mode=fail
```

## What it demonstrates

- Required gradle.properties.
- `allay { configureForLibrary() }` flipping every Allay-generated artifact step off.
- An `@InjectedInterface`-annotated interface — library consumers gain it as a structural parent of the game classes their mixins target.
- Library-side annotation toggles (`annotations { ... }` selectively enabling mixin + injected-interface scanning while disabling entrypoints).
- A library-side [`samplelib.classtweaker`](src/main/resources/samplelib.classtweaker). In library mode the file flows through `processResources` verbatim — no translation at publish time, no manifest field on the library's own `fabric.mod.json` (declaring it is the consumer's job at bundle time). Allay-aware downstream consumers merge this library's entries into their own class tweaker at bundle time.
