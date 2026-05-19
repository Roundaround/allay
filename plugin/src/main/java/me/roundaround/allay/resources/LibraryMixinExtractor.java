package me.roundaround.allay.resources;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.roundaround.allay.util.toml.TomlDocument;
import me.roundaround.allay.util.toml.TomlTable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Extracts mixin config files from each bundled library JAR, rewrites
 * the embedded {@code package} field to match the Phase 11e Shadow
 * relocation rule, renames each file with the consumer's {@code {modId}.}
 * prefix, and returns the new filenames so the active loader's
 * {@link ManifestPatcher} can add them to the consumer manifest's
 * mixin reference list (SPEC §5.4 step 5).
 *
 * <p>Per-loader dispatch happens in {@link #readMixinFilenamesFromManifest}:
 * Fabric/Quilt manifests are JSON ({@code mixins: [...]}); NeoForge/Forge
 * manifests are TOML ({@code [[mixins]] config = "..."}). The output
 * mixin configs themselves are loader-agnostic SpongePowered Mixin JSON,
 * so the rewriting + emit steps are the same regardless.
 *
 * <p>The library's mixin config files (and the manifest entry itself)
 * are excluded from the Phase 11e Shadow JAR output — the consumer's
 * manifest is canonical, and the extracted-and-renamed configs ship
 * inside {@code populateModResources}'s output directory.
 */
public final class LibraryMixinExtractor {

    private LibraryMixinExtractor() {
    }

    /**
     * Walk every bundle JAR; for each, locate the active loader's mod
     * manifest, extract mixin config filenames from it, read each
     * referenced mixin config, rewrite the {@code package} field per the
     * relocation rule, write the rewritten config to {@code outputDir}
     * with the {@code {modId}.} filename prefix, and return the new
     * filenames in the order they were processed.
     *
     * @param jarFiles               Resolved bundle JARs.
     * @param loaderId               Active loader id ({@code fabric}, {@code neoforge},
     *                               {@code forge}, or {@code quilt} once landed).
     * @param modManifestPath        JAR-internal path to the mod manifest
     *                               (from {@code LoaderProfile.modManifestPath()}).
     * @param libraryPackagePrefix   The library's own root package (e.g.
     *                               {@code "me.roundaround.roundalib"}); matched
     *                               against the existing {@code package} field.
     * @param relocatedPackagePrefix The post-Shadow relocation target (e.g.
     *                               {@code "com.example.testmod.roundalib"}).
     * @param modId                  Consumer's mod id; used as the filename prefix.
     * @param outputDir              Where the rewritten configs are written.
     * @return New mixin config filenames, in iteration order, for the consumer
     *         manifest patcher to reference.
     */
    public static List<String> extract(
            Iterable<java.io.File> jarFiles,
            String loaderId,
            String modManifestPath,
            String libraryPackagePrefix,
            String relocatedPackagePrefix,
            String modId,
            Path outputDir) throws IOException {
        Files.createDirectories(outputDir);
        List<String> newFilenames = new ArrayList<>();

        for (java.io.File jarFile : jarFiles) {
            if (!jarFile.isFile()) {
                continue;
            }
            try (FileSystem jarFs = FileSystems.newFileSystem(jarFile.toPath(), (ClassLoader) null)) {
                List<String> mixinFilenames;
                Path manifestPath = jarFs.getPath(modManifestPath);
                if (Files.isRegularFile(manifestPath)) {
                    // Per-loader library JAR (the standard case before TR-003):
                    // the manifest's `mixins` array is the canonical list of
                    // mixin configs to extract.
                    String manifestContent = Files.readString(manifestPath);
                    mixinFilenames = readMixinFilenamesFromManifest(manifestContent, loaderId);
                } else {
                    // Loader-neutral library JAR (TR-017): no manifest at all,
                    // so fall back to scanning the JAR root for *.mixins.json
                    // files. Trove's loader-neutral modules ship a single
                    // mixin config at the root (e.g. `trove-gui.mixins.json`);
                    // a future loader-neutral library with multiple configs
                    // is supported by virtue of the glob picking them all up.
                    // SpongePowered Mixin's JSON format is itself loader-
                    // agnostic, so the file contents need no per-loader
                    // dispatch — same rewrite + emit path as the manifest
                    // case below.
                    mixinFilenames = scanRootMixinConfigs(jarFs);
                }
                if (mixinFilenames.isEmpty()) {
                    continue;
                }

                for (String originalFilename : mixinFilenames) {
                    Path mixinConfigInJar = jarFs.getPath(originalFilename);
                    if (!Files.isRegularFile(mixinConfigInJar)) {
                        // Manifest references a non-existent file — nothing useful to ship.
                        continue;
                    }
                    // Copy the library's mixin config verbatim — DO NOT rewrite
                    // the `package` field here. The dev runtime (`runClient` /
                    // `runServer`) puts the library JAR on `runtimeClasspath`
                    // (via {@code libBundle.extendsFrom(runtimeClasspath)}) at
                    // its ORIGINAL package, so the consumer's renamed config
                    // pointing at the original package finds the mixin
                    // classes; the library's own FMJ also gets discovered as
                    // a separate mod, and sponge-mixin dedupes the resulting
                    // duplicate MixinInfo entries by mixin-class FQN.
                    //
                    // In production, the shadow JAR's bytecode IS relocated.
                    // `LibraryBundleConfigurator.rewriteLibraryResources`
                    // post-processes every `*.mixins.json` at the shadow
                    // JAR's root, applying the dotted + slashed rewrite
                    // ({@code libGroup.libId.*} →
                    // {@code consumerGroup.consumerMod.libId.*}) so the
                    // bundled config matches the relocated bytecode. The
                    // {@code library/relocatedPackagePrefix} parameters to
                    // this method are kept for the {@link #rewritePackage}
                    // static helper (still unit-tested directly) and for
                    // future callers; they're intentionally unused on this
                    // path so dev + prod see consistent
                    // {@code populateModResources} output.
                    String originalContent = Files.readString(mixinConfigInJar);
                    String prefixedName = modId + "." + originalFilename;
                    Path target = outputDir.resolve(prefixedName);
                    if (target.getParent() != null) {
                        Files.createDirectories(target.getParent());
                    }
                    Files.write(target, originalContent.getBytes(StandardCharsets.UTF_8));
                    newFilenames.add(prefixedName);
                }
            }
        }
        return newFilenames;
    }

    /**
     * Manifest-free fallback for TR-017 loader-neutral library JARs:
     * scan the JAR root for {@code *.mixins.json} files and return their
     * filenames in deterministic (lexicographic) order so consumer builds
     * are reproducible regardless of the underlying filesystem's iteration
     * order. Only files DIRECTLY at the JAR root are considered — mixin
     * configs are required to live there by SpongePowered Mixin's own
     * loader (the {@code mixins} array in the loader manifest is just a
     * filename list, paths relative to the JAR root). Subdirectory hits
     * would not be valid mixin configs even if a library shipped them.
     */
    static List<String> scanRootMixinConfigs(FileSystem jarFs) throws IOException {
        Path root = jarFs.getPath("/");
        try (Stream<Path> entries = Files.list(root)) {
            return entries
                    .filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    .filter(name -> name.endsWith(".mixins.json"))
                    .sorted(Comparator.naturalOrder())
                    .toList();
        }
    }

    /**
     * Loader dispatch for "give me the mixin config filenames this manifest
     * references." Fabric/Quilt = JSON {@code mixins: [...]}; NeoForge/Forge =
     * TOML {@code [[mixins]] config = "..."}. All four supported loaders
     * are wired; unknown loaders return an empty list rather than throwing —
     * the orchestrator already logged a one-time warning when the loader's
     * patcher came back null.
     */
    static List<String> readMixinFilenamesFromManifest(String manifestContent, String loaderId) {
        return switch (loaderId) {
            case "fabric", "quilt" -> readMixinsFromJsonManifest(manifestContent);
            case "neoforge", "forge" -> readMixinsFromTomlManifest(manifestContent);
            default -> List.of();
        };
    }

    private static List<String> readMixinsFromJsonManifest(String manifestContent) {
        if (manifestContent == null || manifestContent.isBlank()) {
            return List.of();
        }
        JsonElement parsed = JsonParser.parseString(manifestContent);
        if (!parsed.isJsonObject()) {
            return List.of();
        }
        JsonObject manifest = parsed.getAsJsonObject();
        if (!manifest.has("mixins") || !manifest.get("mixins").isJsonArray()) {
            return List.of();
        }
        List<String> filenames = new ArrayList<>();
        for (JsonElement el : manifest.getAsJsonArray("mixins")) {
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                filenames.add(el.getAsString());
            } else if (el.isJsonObject() && el.getAsJsonObject().has("config")
                    && el.getAsJsonObject().get("config").isJsonPrimitive()) {
                // Fabric also supports {"config": "...", "environment": "..."} entries.
                // Take the config value verbatim; the per-environment grouping is
                // already inside the .mixins.json file itself, so we don't need to
                // round-trip the environment marker here.
                filenames.add(el.getAsJsonObject().get("config").getAsString());
            }
        }
        return filenames;
    }

    private static List<String> readMixinsFromTomlManifest(String manifestContent) {
        if (manifestContent == null || manifestContent.isBlank()) {
            return List.of();
        }
        TomlDocument config = TomlDocument.parse(manifestContent);
        Object mixins = config.get("mixins");
        if (!(mixins instanceof List<?> entries)) {
            return List.of();
        }
        List<String> filenames = new ArrayList<>();
        for (Object entry : entries) {
            if (entry instanceof TomlTable t) {
                Object configValue = t.get("config");
                if (configValue instanceof String s) {
                    filenames.add(s);
                }
            }
        }
        return filenames;
    }

    /**
     * Rewrite the {@code package} field of a SpongePowered Mixin config so
     * the {@code package} value the relocated library expects matches the
     * post-Shadow class layout.
     *
     * <p>Two-pass:
     * <ol>
     *   <li>If the existing value starts with {@code libraryPackagePrefix},
     *       splice in {@code relocatedPackagePrefix}. Preserves any sub-package
     *       suffix the library uses (e.g.
     *       {@code me.roundaround.roundalib.config.mixin → com.example.testmod.roundalib.config.mixin}).</li>
     *   <li>Otherwise leave the value alone — the library's mixin lives in a
     *       package that isn't being relocated, so it's the user's
     *       responsibility to ensure it works.</li>
     * </ol>
     *
     * <p>Output is pretty-printed JSON to match the rest of Allay's
     * generated artifacts.
     */
    static String rewritePackage(String mixinConfig, String libraryPackagePrefix, String relocatedPackagePrefix) {
        JsonElement parsed = JsonParser.parseString(mixinConfig);
        if (!parsed.isJsonObject()) {
            return mixinConfig;
        }
        JsonObject obj = parsed.getAsJsonObject();
        if (obj.has("package") && obj.get("package").isJsonPrimitive()
                && obj.get("package").getAsJsonPrimitive().isString()) {
            String existing = obj.get("package").getAsString();
            if (existing.equals(libraryPackagePrefix)) {
                obj.addProperty("package", relocatedPackagePrefix);
            } else if (existing.startsWith(libraryPackagePrefix + ".")) {
                obj.addProperty("package",
                        relocatedPackagePrefix + existing.substring(libraryPackagePrefix.length()));
            }
        }
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(obj);
    }
}
