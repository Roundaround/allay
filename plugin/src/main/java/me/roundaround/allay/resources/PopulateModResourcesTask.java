package me.roundaround.allay.resources;

import com.google.gson.Gson;
import me.roundaround.allay.annotations.ScanResult;
import me.roundaround.allay.dsl.BundledLibraryArtifact;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.game.PackVersion;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Orchestrates lang merging + mixin config generation +
 * mod-manifest patching. Output lives under {@code {buildDir}/allay/resources/}
 * and is folded into {@code processResources} with INCLUDE duplicate
 * strategy (wired by {@code ResourcesConfigurator}).
 *
 * <p>Lang merging and mixin config generation are loader-agnostic and
 * always run (when there's input to process). Manifest patching dispatches
 * on {@link #getLoaderId()}: {@code fabric} → {@link FabricManifestPatcher},
 * {@code neoforge} / {@code forge} → {@link TomlManifestPatcher}. An
 * unknown loader id logs a warning and skips the manifest step (the
 * consumer's own manifest under {@code src/main/resources/{path}} is then
 * the only source).
 */
public abstract class PopulateModResourcesTask extends DefaultTask {

    public PopulateModResourcesTask() {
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
     * Resolved JARs from the {@code libBundle} configuration. Used to
     * extract per-library {@code assets/{libNamespace}/lang/} files +
     * mixin configs + class tweakers and merge them into the consumer's
     * outputs. Empty when no library is opted in. These JARs are also
     * excluded from the Shadow JAR output's same-named entries — this
     * task is the canonical carrier of the merged consumer-namespaced
     * versions.
     *
     * <p>Per-library identity (asset namespace, package prefix) is derived
     * from {@link #getLibraryArtifacts()} below at task execution time;
     * the bare JAR files don't carry the {@code group:id} metadata needed.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getLibraryBundleJars();

    /**
     * Per-artifact {@code (group, artifactId, file)} snapshots derived
     * from the {@code libBundle} configuration's resolution. Each unique
     * {@code (group, libraryShortName)} pair (where {@code libraryShortName}
     * is the artifact id collapsed to its first dash-segment) defines one
     * {@link LibraryIdentity} whose {@link LibraryIdentity#assetNamespace()
     * assetNamespace} + {@link LibraryIdentity#packagePrefix() packagePrefix}
     * drive the per-library lang / mixin / class-tweaker extraction loop
     * below.
     *
     * <p>{@link BundledLibraryArtifact} is the CC-friendly stand-in for
     * Gradle's own {@code ResolvedArtifactResult}, which the configuration
     * cache refuses to serialize.
     */
    @Input
    public abstract SetProperty<BundledLibraryArtifact> getLibraryArtifacts();

    /**
     * Test fallback — a single-library {@code group:libraryShortName}
     * pair to apply when {@link #getLibraryArtifacts()} is empty. The
     * normal configurator wiring always sets {@code libraryArtifacts}
     * (populated from {@code libBundle}'s resolved artifacts); this
     * fallback exists so functional tests that bypass real Gradle
     * resolution — by setting {@code libraryBundleJars} from
     * {@code files(...)} — can still exercise the per-library extraction
     * code paths.
     *
     * <p>Set both halves together via {@code libraryFallbackGroup.set(...)}
     * + {@code libraryFallbackShortName.set(...)}; either alone is
     * inert. {@code @Optional} so production builds (where
     * {@code libraryArtifacts} is the primary path) leave them unset.
     */
    @Input @Optional public abstract Property<String> getLibraryFallbackGroup();
    @Input @Optional public abstract Property<String> getLibraryFallbackShortName();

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

    /**
     * The {@code pack-version.json} sidecar
     * {@code extractPackVersion} lifts out of the client JAR — the
     * resource pack format this MC version declares for itself. A file
     * input rather than a plain {@code @Input int} so the number is
     * always the game's own answer for the version being built, never a
     * value carried in the plugin.
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getPackVersionFile();

    /**
     * DSL-supplied mod description from {@code allay.description}.
     * Per-loader patchers seed the manifest's description field with this
     * when the consumer's authored manifest doesn't already carry one.
     * Optional — empty string means "DSL didn't set a value", matching
     * how the patcher treats null.
     */
    @Input
    @Optional
    public abstract Property<String> getModDescription();

    /**
     * DSL-supplied mod authors from {@code allay.authors}.
     * Fabric emits as a JSON array; NeoForge / Forge join with
     * {@code ", "} (their schemas use a single string). Empty list means
     * "DSL didn't set a value", matching how the patcher treats null.
     */
    @Input
    public abstract ListProperty<String> getModAuthors();

    /**
     * DSL-supplied source-repository URL from
     * {@code allay.repository}. Fabric writes it under
     * {@code contact.sources}; NeoForge / Forge write it as
     * {@code [[mods]].sourceURL}. Optional — empty string means
     * "DSL didn't set a value", matching how the patcher treats null.
     */
    @Input
    @Optional
    public abstract Property<String> getModRepository();

    @Input
    @Optional
    public abstract Property<String> getModHomepage();

    @Input
    @Optional
    public abstract Property<String> getModIssues();

    @Input
    @Optional
    public abstract Property<String> getModLicense();

    @Input
    @Optional
    public abstract Property<String> getModDisplayName();

    @Input
    @Optional
    public abstract Property<String> getModIcon();

    @Input
    @Optional
    public abstract Property<String> getModLogoFile();

    @Input
    @Optional
    public abstract Property<String> getModRequiredSide();

    @Input
    public abstract Property<String> getModManifestPath();

    /**
     * Where to find the consumer's authored Class Tweaker source,
     * relative to {@code src/main/resources/}. Always
     * {@code {modId}.classtweaker} regardless of active loader — the
     * Class Tweaker format is the universal source.
     *
     * <p>When the file at this path exists, the task either copies it
     * through (Fabric — see {@link #getNativeOutputPath()}) or parses +
     * translates it to the loader's native format (NeoForge / Forge).
     */
    @Input
    public abstract Property<String> getClassTweakerSourcePath();

    /**
     * Where to write the loader's native class-tweaking file,
     * relative to the populate output directory's root and to the JAR's
     * root: {@code {modId}.classtweaker} for Fabric, where source and
     * output are the same file; {@code META-INF/accesstransformer.cfg}
     * for NeoForge/Forge, where the AT translation lands. Resolved by
     * {@link me.roundaround.allay.runs.LoaderProfile#accessTransformsPath(String)}.
     *
     * <p>When source and output paths are equal (Fabric) the source file
     * is copied through verbatim; when they differ (NeoForge / Forge)
     * the source is parsed via
     * {@link me.roundaround.allay.classtweaker.ClassTweakerParser} and
     * translated to AT via
     * {@link me.roundaround.allay.classtweaker.AccessTransformerWriter}.
     */
    @Input
    public abstract Property<String> getNativeOutputPath();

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
        // Every run regenerates the whole dir; a file whose source is gone (a deleted classtweaker's AT) must not survive.
        LibraryLangExtractor.deleteRecursively(outputDir);
        Files.createDirectories(outputDir);

        // Step 1: lang merging (loader-agnostic) — output to assets/{modId}/lang/.
        // Sources are: (a) project lang files under src/main/resources/assets/{modId}/lang/,
        // and (b) library JAR entries under assets/{libNamespace}/lang/ extracted to a temp
        // directory inside outputDir. Project entries come BEFORE library entries in the
        // sources list — but LangFileMerger does a putAll loop where later entries OVERWRITE
        // earlier ones on key collisions (so we add library FIRST, project SECOND, and
        // project keys win on collision ("consumer overrides library").
        Path langOutDir = outputDir.resolve("assets").resolve(modId).resolve("lang");
        Path libraryLangExtract = outputDir.resolve(".library-lang-extract");
        // Wipe before re-extracting so a stale entry from a previous run with different
        // bundle contents doesn't sneak in.
        LibraryLangExtractor.deleteRecursively(libraryLangExtract);

        List<Path> langSources = new ArrayList<>();
        Map<LibraryIdentity, List<File>> libraryGroups = groupJarsByLibrary();
        for (Map.Entry<LibraryIdentity, List<File>> entry : libraryGroups.entrySet()) {
            // Each library walks its own assets/{libNamespace}/lang/* tree.
            // Multi-library lang files merge into the same consumer output;
            // collisions resolve via LangFileMerger's "last write wins"
            // semantics, which the loop order below makes deterministic.
            langSources.addAll(LibraryLangExtractor.extract(
                    entry.getValue(),
                    entry.getKey().assetNamespace(),
                    libraryLangExtract));
        }
        if (resourcesDir != null) {
            langSources.addAll(collectLangSources(resourcesDir, modId));
        }
        // Pick up lang files from any additional resource roots — typically
        // the source-merged common/ dir in multi-loader builds. The primary
        // resourcesDir's entries already came in above; addAll-ing here in
        // declaration order means later roots override earlier ones on key
        // collisions (which match the "consumer overrides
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

        // Step 1c: mirror non-lang library assets into the consumer's
        // namespace. The shadow JAR step (LibraryBundleConfigurator
        // .rewriteLibraryResources) moves assets/{libNs}/* → assets/{modId}/*
        // in the production JAR, but dev-mode JavaExec runs against the
        // unmodified library JARs on the classpath. Writing the mirrored
        // copies into the populate output (which processResources folds
        // into the main source set's resources dir) closes that gap so
        // texture lookups like Identifier.of(modId, "icon/...") resolve in
        // both runClient and the assembled JAR. lang/ is excluded — it has
        // its own merge path above.
        for (Map.Entry<LibraryIdentity, List<File>> entry : libraryGroups.entrySet()) {
            LibraryAssetExtractor.extract(
                    entry.getValue(),
                    entry.getKey().assetNamespace(),
                    modId,
                    outputDir);
        }

        // Step 3 (out of order — emit configs first so Step 2's manifest can reference them):
        // mixin config generation (loader-agnostic).
        List<String> mixinConfigFilenames = new ArrayList<>(MixinConfigGenerator.generate(
                modId, scanResult.mixins(), resourcesDir, outputDir));

        // Step 3b: extract + rewrite library mixin configs.
        // Once per library: parse the active loader's manifest to find the
        // mixin config references, read each one, rewrite its `package` field
        // from the library's own prefix to the post-Shadow-relocation target
        // ({groupId}.{modId}.{libId}), write into outputDir with the {modId}.
        // filename prefix, and add the new filenames to the list passed to
        // the manifest patcher so the consumer manifest references them too.
        String groupId = getGroupId().get();
        for (Map.Entry<LibraryIdentity, List<File>> entry : libraryGroups.entrySet()) {
            LibraryIdentity identity = entry.getKey();
            String relocatedPrefix = groupId + "." + modId + "." + identity.id();
            List<String> libraryMixinFilenames = LibraryMixinExtractor.extract(
                    entry.getValue(),
                    getLoaderId().get(),
                    getModManifestPath().get(),
                    identity.packagePrefix(),
                    relocatedPrefix,
                    modId,
                    outputDir);
            mixinConfigFilenames.addAll(libraryMixinFilenames);
        }

        // Step 1b: class tweakers / access transformers.
        // Consumer authors `{modId}.classtweaker` in src/main/resources/;
        // depending on loader we either copy through verbatim
        // (Fabric — source IS the runtime artifact) or parse + translate
        // to AT (NeoForge / Forge — runtime reads
        // META-INF/accesstransformer.cfg). Library-merge support lands
        // in P20.6.
        emitNativeClassTweakerOutput(resourcesDir, outputDir);

        // Step 1d: pack.mcmeta synthesis (loader-agnostic). Forge's
        // ResourcePackLoader.findPacks calls vanilla Pack.readPackMetadata
        // which returns null on a missing pack.mcmeta — the per-mod pack
        // is then dropped silently (only a "Missing metadata in pack
        // mod:{modId}" WARN logged) and every blockstate / model / texture
        // from the mod renders as the magenta/black missing texture in
        // dev runs. NeoForge and Fabric both tolerate the absence, but
        // emitting on every loader keeps the produced JAR uniform across
        // them (and the field is read by the data-pack repository on the
        // server side regardless of loader). Skipped when the consumer
        // hand-authored a pack.mcmeta in any of their resource srcDirs.
        List<Path> additionalDirs = new ArrayList<>();
        for (File extra : getAdditionalResourcesDirs().getFiles()) {
            if (extra.isDirectory()) {
                additionalDirs.add(extra.toPath());
            }
        }
        PackVersion packVersion = PackVersion.fromJson(
                Files.readString(getPackVersionFile().get().getAsFile().toPath()));
        PackMetadataWriter.writeIfMissing(
                resourcesDir,
                additionalDirs,
                getModDescription().getOrNull(),
                modId,
                packVersion,
                outputDir);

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
        // Pass the OUTPUT path to the patcher ONLY
        // when emitNativeClassTweakerOutput actually wrote a file at
        // it. When the consumer didn't author a class tweaker, the
        // patcher gets null and skips the manifest hook.
        String accessTransformsPath = resolveNativeOutputPath(outputDir);

        // Fold library entrypoints into the consumer's manifest. shadowJar
        // shades libBundle JARs into the consumer jar, so the loader sees
        // only the consumer's manifest; folding the library FQNs here is
        // what bootstraps each library's initialization. Loader-gated to
        // Fabric inside the extractor (NeoForge and Forge don't have an
        // entrypoint-map model on the manifest side).
        java.util.Map<String, java.util.Set<String>> libraryEntrypoints =
                LibraryEntrypointExtractor.extract(
                        getLibraryBundleJars().getFiles(),
                        manifestRelative,
                        getLoaderId().get());
        // Snapshot to List<String> per type so PatchContext (a record)
        // doesn't carry mutable Set references — keeps the context defensible
        // for caching / cross-thread reuse.
        java.util.Map<String, List<String>> libraryEntrypointsList = new LinkedHashMap<>();
        for (var e : libraryEntrypoints.entrySet()) {
            libraryEntrypointsList.put(e.getKey(), List.copyOf(e.getValue()));
        }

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
                accessTransformsPath,
                getModLicense().getOrNull(),
                getModDisplayName().getOrNull(),
                getModDescription().getOrNull(),
                getModAuthors().getOrElse(List.of()),
                getModRepository().getOrNull(),
                getModHomepage().getOrNull(),
                getModIssues().getOrNull(),
                getModIcon().getOrNull(),
                getModLogoFile().getOrNull(),
                getModRequiredSide().getOrNull(),
                libraryEntrypointsList);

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
     * Return the output path the manifest patcher should declare in
     * the loader's manifest hook. Non-null only
     * when {@link #emitNativeClassTweakerOutput} actually wrote a file
     * at the output path — that's the same precondition: source file
     * was authored under {@code src/main/resources/}. Returns the
     * relative path on success so the manifest hook can reference
     * exactly what landed in the JAR.
     */
    private String resolveNativeOutputPath(Path outputDir) {
        String relativePath = getNativeOutputPath().getOrElse("");
        if (relativePath.isBlank()) {
            return null;
        }
        Path emitted = outputDir.resolve(relativePath);
        return Files.isRegularFile(emitted) ? relativePath : null;
    }

    /**
     * Group {@link #getLibraryBundleJars()} files by the {@link LibraryIdentity}
     * derived from the matching {@link #getLibraryArtifacts()}. Returns an
     * empty map when {@code libBundle} has no resolved artifacts.
     *
     * <p>The identity collapse rule matches
     * {@link LibraryBundleConfigurator#collapseToLibraryShortName}: an artifact
     * id like {@code trove-fabric-core} collapses to library short name
     * {@code trove}, so {@code trove-fabric-core.jar} and
     * {@code trove-fabric-gui.jar} share the same {@code LibraryIdentity}
     * and get scanned for assets / mixin configs / class tweakers under the
     * same namespace ({@code trove}).
     */
    private Map<LibraryIdentity, List<File>> groupJarsByLibrary() {
        Map<LibraryIdentity, List<File>> grouped = new LinkedHashMap<>();
        var artifacts = getLibraryArtifacts().getOrElse(java.util.Set.of());
        for (BundledLibraryArtifact artifact : artifacts) {
            LibraryIdentity identity = artifact.identity();
            grouped.computeIfAbsent(identity, k -> new ArrayList<>()).add(artifact.file());
        }
        // Test fallback path — see getLibraryFallbackGroup() javadoc.
        if (grouped.isEmpty()
                && getLibraryFallbackGroup().isPresent()
                && getLibraryFallbackShortName().isPresent()
                && !getLibraryBundleJars().isEmpty()) {
            LibraryIdentity fallback = new LibraryIdentity(
                    getLibraryFallbackGroup().get(),
                    getLibraryFallbackShortName().get());
            List<File> jars = new ArrayList<>(getLibraryBundleJars().getFiles());
            grouped.put(fallback, jars);
        }
        return grouped;
    }

    /**
     * Read the consumer's class tweaker
     * source (always {@code {modId}.classtweaker} under
     * {@code src/main/resources/}), parse library class tweakers from
     * each bundled JAR's {@code {libNamespace}.classtweaker} entry,
     * union them with the consumer's, and emit the result to the
     * loader's native output path.
     *
     * <p>Three execution paths:
     *
     * <ul>
     *   <li><b>No consumer source + no library sources</b>: skip — no
     *       output file emitted, no manifest hook patched in.</li>
     *   <li><b>Consumer source only, no library sources, source path
     *       equals output path (Fabric)</b>: copy the consumer file
     *       through verbatim. Preserves original comments and whitespace.</li>
     *   <li><b>Consumer source only, no library sources, source ≠
     *       output (NeoForge / Forge)</b>: parse + translate to AT.</li>
     *   <li><b>Library sources present</b> (with or without consumer
     *       source): parse the consumer source if any, union with the
     *       library models (consumer wins on canonical-key collisions),
     *       then emit the merged model as either
     *       canonical class-tweaker text (Fabric) or AT (NeoForge /
     *       Forge). Verbatim formatting is lost in this case — the file
     *       is regenerated from the parsed model.</li>
     * </ul>
     *
     * <p>Library originals are stripped from Shadow output by the
     * scoped exclude in {@code LibraryBundleConfigurator} (same shape
     * as the {@code *.mixins.json} exclude).
     */
    private void emitNativeClassTweakerOutput(Path resourcesDir, Path outputDir) throws IOException {
        String sourcePath = getClassTweakerSourcePath().getOrElse("");
        String outputPath = getNativeOutputPath().getOrElse("");
        if (sourcePath.isBlank() || outputPath.isBlank()) {
            return;
        }

        // Library class tweakers, if any — one extraction pass per
        // library, walking each library's own {libNamespace}.classtweaker
        // entry. Empty libBundle → empty groups → empty list.
        List<me.roundaround.allay.classtweaker.ClassTweaker> librarySources = new ArrayList<>();
        Map<LibraryIdentity, List<File>> ctLibraryGroups = groupJarsByLibrary();
        for (Map.Entry<LibraryIdentity, List<File>> entry : ctLibraryGroups.entrySet()) {
            librarySources.addAll(LibraryClassTweakerExtractor.extract(
                    entry.getValue(),
                    entry.getKey().assetNamespace()));
        }

        Path source = resolveClassTweakerSource(resourcesDir, sourcePath);
        boolean consumerExists = source != null;

        if (!consumerExists && librarySources.isEmpty()) {
            return;
        }

        Path target = outputDir.resolve(outputPath);
        Files.createDirectories(target.getParent() == null ? outputDir : target.getParent());

        // Fast path: no library merge needed. Preserve verbatim
        // formatting for the Fabric pass-through.
        if (librarySources.isEmpty()) {
            if (sourcePath.equals(outputPath)) {
                Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                return;
            }
            me.roundaround.allay.classtweaker.ClassTweaker parsed;
            try (var reader = Files.newBufferedReader(source)) {
                parsed = me.roundaround.allay.classtweaker.ClassTweakerParser.parse(reader);
            }
            Files.writeString(target,
                    me.roundaround.allay.classtweaker.AccessTransformerWriter.write(parsed));
            return;
        }

        // Library merge path. Consumer first so it wins on collisions
        // (ClassTweaker.union dedupes by first-seen on canonical key).
        List<me.roundaround.allay.classtweaker.ClassTweaker> mergeSources = new ArrayList<>();
        if (consumerExists) {
            try (var reader = Files.newBufferedReader(source)) {
                mergeSources.add(me.roundaround.allay.classtweaker.ClassTweakerParser.parse(reader));
            }
        }
        mergeSources.addAll(librarySources);
        me.roundaround.allay.classtweaker.ClassTweaker merged =
                me.roundaround.allay.classtweaker.ClassTweaker.union(mergeSources);

        if (sourcePath.equals(outputPath)) {
            // Fabric: emit canonical class-tweaker text.
            Files.writeString(target,
                    me.roundaround.allay.classtweaker.ClassTweakerWriter.write(merged));
        } else {
            // NeoForge / Forge: emit AT (Fabric-only directives in the
            // merged model are silently dropped (Fabric-only directives have no AT analog).
            Files.writeString(target,
                    me.roundaround.allay.classtweaker.AccessTransformerWriter.write(merged));
        }
    }

    private Path resolveClassTweakerSource(Path primaryDir, String sourcePath) {
        if (primaryDir != null) {
            Path candidate = primaryDir.resolve(sourcePath);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        for (File extra : getAdditionalResourcesDirs().getFiles()) {
            if (extra.isDirectory()) {
                Path candidate = extra.toPath().resolve(sourcePath);
                if (Files.isRegularFile(candidate)) {
                    return candidate;
                }
            }
        }
        return null;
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
     * Construct the patcher per active loader. All three supported loaders
     * are wired; an unknown {@code loaderId} returns {@code null} and the
     * task short-circuits with a clear warning.
     */
    private static ManifestPatcher patcherFor(String loaderId) {
        return switch (loaderId) {
            case "fabric" -> new FabricManifestPatcher();
            case "neoforge" -> new TomlManifestPatcher("neoforge");
            case "forge" -> new TomlManifestPatcher("forge");
            default -> null;
        };
    }
}
