package me.roundaround.allay.resources;

import com.google.gson.Gson;
import me.roundaround.allay.annotations.ScanResult;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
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

    /**
     * The primary project resources dir — the consumer's
     * {@code src/main/resources/}. Used for the source mod manifest
     * (when one exists) and as the default location for hand-authored
     * mixin configs whose generated content this task augments. Lang
     * files are picked up across BOTH this dir and
     * {@link #getAdditionalResourcesDirs()} so source-merge layouts
     * (e.g. fabric/src + common/src) get full coverage.
     */
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    @Optional
    public abstract DirectoryProperty getProjectResourcesDir();

    /**
     * Additional resource roots beyond {@link #getProjectResourcesDir()}.
     * Lang files in any of these dirs flow into the merged
     * {@code assets/{modId}/lang/} output. Mixin configs and source
     * manifests are NOT searched here — those have a single canonical
     * home (the primary dir). Empty when the consumer's main source set
     * has only one resource root.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getAdditionalResourcesDirs();

    /**
     * Resolved JARs from the {@code {libId}Bundle} configuration. Used to
     * extract per-library {@code assets/{libId}/lang/} files and merge them
     * into the consumer's lang output (SPEC §5.4 step 4). Empty when no
     * library is opted in. Library lang files are also implicitly excluded
     * from the Shadow JAR output by Phase 11e — this task is the canonical
     * carrier of merged lang content.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getLibraryBundleJars();

    /**
     * Asset namespace under which the library publishes resources, e.g.
     * {@code "roundalib"} or {@code "trove"}. Drives the
     * {@code assets/{libNamespace}/lang/} extraction path. Empty when no
     * library is opted in (the lang-extraction step short-circuits).
     */
    @Input
    @Optional
    public abstract Property<String> getLibraryAssetNamespace();

    /**
     * The library's own root package — e.g. {@code "me.roundaround.roundalib"}
     * — derived from {@link me.roundaround.allay.dsl.LibraryIdentity#packagePrefix()}.
     * Drives the rewrite of each library mixin config's {@code package} field
     * so it points at the post-Shadow-relocation namespace
     * ({@link #getRelocatedLibraryPackagePrefix()}). Empty when no library
     * is opted in (the mixin-extraction step short-circuits).
     */
    @Input
    @Optional
    public abstract Property<String> getLibraryPackagePrefix();

    /**
     * The post-Shadow target package — {@code {groupId}.{modId}.{libId}}.
     * Each library mixin config's {@code package} field is rewritten from
     * {@link #getLibraryPackagePrefix()} to this value so the rewritten
     * config matches the relocated bytecode the Shadow JAR will produce in
     * Phase 11e.
     */
    @Input
    @Optional
    public abstract Property<String> getRelocatedLibraryPackagePrefix();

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

    /**
     * Conventional path for the active loader's visibility-widening file
     * (SPEC §5.17), relative to {@code src/main/resources/} and to the
     * output JAR's root: {@code {modId}.accesswidener} for Fabric/Quilt,
     * {@code META-INF/accesstransformer.cfg} for NeoForge/Forge.
     * Resolved by {@link me.roundaround.allay.runs.LoaderProfile#accessTransformsPath(String)}.
     *
     * <p>The task uses this to locate a hand-authored consumer file
     * under {@code resourcesDir} and copy it verbatim to {@code outputDir}.
     * No format parsing happens at this stage — that's library-merge
     * territory (P20.4). MC 26.1+ ships with non-obfuscated names so the
     * file the consumer wrote IS the file the loader reads at runtime
     * (SPEC §1.2: no remap step).
     */
    @Input
    public abstract Property<String> getAccessTransformsPath();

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
        // Sources are: (a) project lang files under src/main/resources/assets/{modId}/lang/,
        // and (b) library JAR entries under assets/{libNamespace}/lang/ extracted to a temp
        // directory inside outputDir. Project entries come BEFORE library entries in the
        // sources list — but LangFileMerger does a putAll loop where later entries OVERWRITE
        // earlier ones on key collisions (so we add library FIRST, project SECOND, and
        // project keys win on collision per SPEC §5.4 step 4 "consumer overrides library").
        Path langOutDir = outputDir.resolve("assets").resolve(modId).resolve("lang");
        Path libraryLangExtract = outputDir.resolve(".library-lang-extract");
        // Wipe before re-extracting so a stale entry from a previous run with different
        // bundle contents doesn't sneak in.
        LibraryLangExtractor.deleteRecursively(libraryLangExtract);

        List<Path> langSources = new ArrayList<>();
        if (!getLibraryBundleJars().isEmpty() && getLibraryAssetNamespace().isPresent()) {
            langSources.addAll(LibraryLangExtractor.extract(
                    getLibraryBundleJars(),
                    getLibraryAssetNamespace().get(),
                    libraryLangExtract));
        }
        if (resourcesDir != null) {
            langSources.addAll(collectLangSources(resourcesDir, modId));
        }
        // Pick up lang files from any additional resource roots — typically
        // the source-merged common/ dir in multi-loader builds. The primary
        // resourcesDir's entries already came in above; addAll-ing here in
        // declaration order means later roots override earlier ones on key
        // collisions (which match the SPEC §5.4 "consumer overrides
        // library" tie-breaking direction).
        for (java.io.File extra : getAdditionalResourcesDirs().getFiles()) {
            if (extra.isDirectory()) {
                langSources.addAll(collectLangSources(extra.toPath(), modId));
            }
        }
        if (!langSources.isEmpty()) {
            LangFileMerger.merge(langSources, Map.of(
                    "modId", modId,
                    "version", getFullVersion().get()
            ), langOutDir);
        }
        // Tidy up the staging dir — its contents are merged into langOutDir
        // and don't need to ship as standalone files inside the output dir.
        LibraryLangExtractor.deleteRecursively(libraryLangExtract);

        // Step 3 (out of order — emit configs first so Step 2's manifest can reference them):
        // mixin config generation (loader-agnostic).
        List<String> mixinConfigFilenames = new ArrayList<>(MixinConfigGenerator.generate(
                modId, scanResult.mixins(), resourcesDir, outputDir));

        // Step 3b: extract + rewrite library mixin configs (SPEC §5.4 step 5).
        // Walk each bundle JAR, parse the active loader's manifest to find the
        // mixin config references, read each one, rewrite its `package` field to
        // the post-Shadow-relocation target, write into outputDir with the
        // {modId}. filename prefix, and add the new filenames to the list passed
        // to the manifest patcher so the consumer manifest references them too.
        if (!getLibraryBundleJars().isEmpty()
                && getLibraryPackagePrefix().isPresent()
                && getRelocatedLibraryPackagePrefix().isPresent()) {
            List<String> libraryMixinFilenames = LibraryMixinExtractor.extract(
                    getLibraryBundleJars(),
                    getLoaderId().get(),
                    getModManifestPath().get(),
                    getLibraryPackagePrefix().get(),
                    getRelocatedLibraryPackagePrefix().get(),
                    modId,
                    outputDir);
            mixinConfigFilenames.addAll(libraryMixinFilenames);
        }

        // Step 1b: access wideners / access transformers (SPEC §5.17).
        // Discovery only — copy the consumer's hand-authored file from
        // resourcesDir to outputDir at the same relative path. Library
        // merge + manifest hook emission land in later phases.
        copyAccessTransformsIfPresent(resourcesDir, outputDir);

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
        // SPEC §5.17 step 3: pass the AW/AT path to the patcher ONLY when
        // the consumer authored a file at that path (copyAccessTransformsIfPresent
        // emitted it into outputDir). When no file exists, the patcher
        // gets null and skips the manifest hook.
        String accessTransformsPath = resolveAccessTransformsPath(outputDir);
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
                mixinConfigFilenames,
                accessTransformsPath);

        ManifestPatcher.PatchResult patchResult = patcher.patch(sourceManifest, context);
        Path manifestOut = outputDir.resolve(manifestRelative);
        Files.createDirectories(manifestOut.getParent() == null ? outputDir : manifestOut.getParent());
        Files.writeString(manifestOut, patchResult.manifestContent());

        // Write any patcher-requested sidecar files (NeoForge/Forge ship the
        // interface injection map as a sidecar JSON referenced from the TOML
        // manifest). Paths are relative to the populate output directory's
        // root — matching what the manifest references.
        for (ManifestPatcher.SidecarFile sidecar : patchResult.sidecars()) {
            Path target = outputDir.resolve(sidecar.relativePath());
            Files.createDirectories(target.getParent() == null ? outputDir : target.getParent());
            Files.writeString(target, sidecar.content());
        }

        getLogger().lifecycle(
                "Resources: {} mixin configs, manifest written to {}, {} sidecar(s)",
                mixinConfigFilenames.size(),
                outputDir.relativize(manifestOut),
                patchResult.sidecars().size());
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

    /**
     * Return the AW/AT path the manifest patcher should declare in the
     * loader's manifest hook (SPEC §5.17 step 3). Non-null only when
     * the copy step actually emitted a file at the configured path —
     * that's the same precondition: source file was authored under
     * {@code src/main/resources/}. Returns the relative path on success
     * so the manifest hook can reference exactly what landed in the JAR.
     */
    private String resolveAccessTransformsPath(Path outputDir) {
        String relativePath = getAccessTransformsPath().getOrElse("");
        if (relativePath.isBlank()) {
            return null;
        }
        Path emitted = outputDir.resolve(relativePath);
        return Files.isRegularFile(emitted) ? relativePath : null;
    }

    /**
     * SPEC §5.17 step 1: discovery. If the consumer authored a file at
     * the active loader's {@code accessTransformsPath()} under
     * {@code src/main/resources/}, copy it through to the output dir at
     * the same relative path. No content rewrites — MC 26.1+ ships with
     * non-obfuscated names so the file the consumer wrote IS the file
     * the loader reads at runtime.
     *
     * <p>Skipped silently when {@code resourcesDir} is null (no source
     * resource roots), the path property is unset/blank, or no file
     * exists at the expected path. The library-merge case (where library
     * JARs contribute their own AW/AT entries) lands in P20.4.
     */
    private void copyAccessTransformsIfPresent(Path resourcesDir, Path outputDir) throws IOException {
        if (resourcesDir == null) {
            return;
        }
        String relativePath = getAccessTransformsPath().getOrElse("");
        if (relativePath.isBlank()) {
            return;
        }
        Path source = resourcesDir.resolve(relativePath);
        if (!Files.isRegularFile(source)) {
            return;
        }
        Path target = outputDir.resolve(relativePath);
        Files.createDirectories(target.getParent() == null ? outputDir : target.getParent());
        Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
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
     * Construct the patcher per active loader. Fabric, NeoForge, and
     * Forge are wired; Quilt's patcher is the remaining stretch
     * implementation.
     */
    private static ManifestPatcher patcherFor(String loaderId) {
        return switch (loaderId) {
            case "fabric" -> new FabricManifestPatcher();
            case "neoforge" -> new TomlManifestPatcher("neoforge");
            case "forge" -> new TomlManifestPatcher("forge");
            // case "quilt" -> new QuiltManifestPatcher();   // stretch
            default -> null;
        };
    }
}
