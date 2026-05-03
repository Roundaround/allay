package me.roundaround.allay.resources;

import com.google.gson.Gson;
import me.roundaround.allay.annotations.ScanResult;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.SkipWhenEmpty;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Orchestrates SPEC §5.5: lang merging + mixin config generation +
 * mod-manifest patching. Output lives under {@code {buildDir}/allay/resources/}
 * and is folded into {@code processResources} with INCLUDE duplicate
 * strategy (wired by {@code ResourcesConfigurator}).
 *
 * <p>Lang merging and mixin config generation are loader-agnostic and
 * always run (when there's input to process). Manifest patching dispatches
 * on {@link #getLoaderId()}: {@code fabric} → {@link FabricManifestPatcher};
 * other loaders log a one-time warning and skip the manifest step (until
 * NeoForge/Forge/Quilt patchers land — for now the consumer must ship a
 * complete manifest of their own under {@code src/main/resources/{path}}).
 */
public abstract class PopulateModResourcesTask extends DefaultTask {

    public PopulateModResourcesTask() {
        setGroup("Allay");
        setDescription("Merges lang files, generates mixin configs, and patches the mod manifest.");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getScanResultFile();

    @InputDirectory
    @SkipWhenEmpty
    @PathSensitive(PathSensitivity.RELATIVE)
    @Optional
    public abstract DirectoryProperty getProjectResourcesDir();

    @Input
    public abstract Property<String> getGroupId();

    @Input
    public abstract Property<String> getModId();

    @Input
    public abstract Property<String> getModVersion();

    @Input
    public abstract Property<String> getFullVersion();

    @Input
    public abstract Property<String> getMinecraftVersion();

    @Input
    public abstract Property<String> getLoaderVersion();

    @Input
    public abstract Property<String> getAllayVersion();

    @Input
    @Optional
    public abstract Property<String> getFabricApiVersion();

    @Input
    public abstract Property<String> getLoaderId();

    @Input
    public abstract Property<String> getModManifestPath();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void populate() throws IOException {
        ScanResult scanResult = readScanResult();
        Path resourcesDir = getProjectResourcesDir().isPresent()
                ? getProjectResourcesDir().get().getAsFile().toPath()
                : null;
        Path outputDir = getOutputDirectory().get().getAsFile().toPath();
        String modId = getModId().get();

        // Step 1: lang merging (loader-agnostic) — output to assets/{modId}/lang/.
        if (resourcesDir != null) {
            Path langOutDir = outputDir.resolve("assets").resolve(modId).resolve("lang");
            List<Path> langSources = collectLangSources(resourcesDir, modId);
            LangFileMerger.merge(langSources, Map.of(
                    "modId", modId,
                    "version", getFullVersion().get()
            ), langOutDir);
        }

        // Step 3 (out of order — emit configs first so Step 2's manifest can reference them):
        // mixin config generation (loader-agnostic).
        List<String> mixinConfigFilenames = MixinConfigGenerator.generate(
                modId, scanResult.mixins(), resourcesDir, outputDir);

        // Step 2: mod manifest patching (loader-specific dispatch).
        ManifestPatcher patcher = patcherFor(getLoaderId().get());
        if (patcher == null) {
            getLogger().warn(
                    "Allay: mod-manifest patching for loader '{}' is not yet implemented. "
                            + "Lang merging + mixin config generation still ran. "
                            + "Provide a complete '{}' in src/main/resources for now.",
                    getLoaderId().get(), getModManifestPath().get());
            return;
        }

        String manifestRelative = getModManifestPath().get();
        String sourceManifest = readSourceManifest(resourcesDir, manifestRelative);
        PatchContext context = new PatchContext(
                getGroupId().get(),
                modId,
                getModVersion().get(),
                getFullVersion().get(),
                getMinecraftVersion().get(),
                getLoaderVersion().get(),
                getAllayVersion().get(),
                getFabricApiVersion().getOrNull(),
                scanResult,
                mixinConfigFilenames);

        String patched = patcher.patch(sourceManifest, context);
        Path manifestOut = outputDir.resolve(manifestRelative);
        Files.createDirectories(manifestOut.getParent() == null ? outputDir : manifestOut.getParent());
        Files.writeString(manifestOut, patched);

        getLogger().lifecycle(
                "Resources: {} mixin configs, manifest written to {}",
                mixinConfigFilenames.size(),
                outputDir.relativize(manifestOut));
    }

    private ScanResult readScanResult() throws IOException {
        Path scanResultPath = getScanResultFile().get().getAsFile().toPath();
        String json = Files.readString(scanResultPath);
        return new Gson().fromJson(json, ScanResult.class);
    }

    private static List<Path> collectLangSources(Path resourcesDir, String modId) throws IOException {
        Path langDir = resourcesDir.resolve("assets").resolve(modId).resolve("lang");
        if (!Files.isDirectory(langDir)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(langDir)) {
            List<Path> sources = new ArrayList<>();
            for (Path p : (Iterable<Path>) walk::iterator) {
                if (Files.isRegularFile(p) && p.toString().endsWith(".json")) {
                    sources.add(p);
                }
            }
            return sources;
        }
    }

    private static String readSourceManifest(Path resourcesDir, String relativePath) throws IOException {
        if (resourcesDir == null) {
            return null;
        }
        Path source = resourcesDir.resolve(relativePath);
        if (!Files.isRegularFile(source)) {
            return null;
        }
        return Files.readString(source);
    }

    /**
     * Construct the patcher per active loader. Currently only Fabric is
     * implemented; the other slots will be filled when their patchers land.
     */
    private static ManifestPatcher patcherFor(String loaderId) {
        return switch (loaderId) {
            case "fabric" -> new FabricManifestPatcher();
            // case "neoforge" -> new NeoForgeManifestPatcher();
            // case "forge" -> new ForgeManifestPatcher();
            // case "quilt" -> new QuiltManifestPatcher();
            default -> null;
        };
    }
}
