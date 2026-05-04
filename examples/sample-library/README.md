# sample-library

Demonstrates Allay's library mode (SPEC §4.5 / §11f). `configureForLibrary()` flips the project into "this project IS the library" mode, which disables `populateModResources`, `generateConstants`, `generateBundleInfo`, and the relocating shadow JAR. The library publishes a normal `jar` as its primary artifact — consumers bundle it via [`sample-consumer`](../sample-consumer/)'s `library { coordinates.set("com.example:samplelib") }` block.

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
