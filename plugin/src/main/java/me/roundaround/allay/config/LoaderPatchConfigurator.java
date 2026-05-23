package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.game.ExtractServerFromBundleTask;
import me.roundaround.allay.game.FetchGameJarsTask;
import me.roundaround.allay.game.ForgeMergeMinecraftJarsTask;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.HoistedTaskNames;
import me.roundaround.allay.game.MergeMinecraftJarsTask;
import me.roundaround.allay.game.ResolveGameLibrariesTask;
import me.roundaround.allay.gamepatch.PatchClientJarForLaunchTask;
import me.roundaround.allay.loaderpatch.ApplyBinpatchesTask;
import me.roundaround.allay.loaderpatch.ApplyBytecodeAccessTransformersTask;
import me.roundaround.allay.loaderpatch.ApplyForgeSidedAnnotationStrippersTask;
import me.roundaround.allay.loaderpatch.ApplyLoaderAccessTransformersTask;
import me.roundaround.allay.loaderpatch.ApplyLoaderPatchesTask;
import me.roundaround.allay.loaderpatch.ExtractBinpatchesTask;
import me.roundaround.allay.loaderpatch.ExtractForgeSidedAnnotationStrippersTask;
import me.roundaround.allay.loaderpatch.ExtractLoaderAccessTransformersTask;
import me.roundaround.allay.loaderpatch.ExtractLoaderPatchesTask;
import me.roundaround.allay.properties.LoaderBinpatcherConfigValueSource;
import me.roundaround.allay.properties.LoaderNormalizationZipCoordValueSource;
import me.roundaround.allay.properties.LoaderSideAnnotationStrippersValueSource;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.sources.GenGameSourcesTask;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.Dependency;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.TaskProvider;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Wires the SPEC §5.20 / AL-046 loader source-patch pipeline for
 * NeoForge and Forge subprojects.
 *
 * <h2>Pipeline shape</h2>
 *
 * Per loader subproject:
 *
 * <pre>
 * fetchGameJars ─┐
 *                 ├─→ mergeMinecraftJars ─→ genGameSources ─┐
 * (installertools)┘                                          │
 *                                                            ▼
 *               extractNeoFormPatches (from userdev's `mcp` zip)
 *                                                            │
 *                                                            ▼
 *                                            applyNeoFormPatches
 *                                                            │
 *               extractLoaderPatches (from userdev jar)      │
 *                                                            ▼
 *                                            applyLoaderPatches
 *                                                            │
 *                                                            ▼
 *                                      (Phase 2: compile + AT pass)
 * </pre>
 *
 * <ol>
 *   <li>{@code :extractNeoFormPatches} / {@code :applyNeoFormPatches}
 *       (Phase 1.6) — pulls the {@code mcp} coord (e.g.
 *       {@code net.neoforged:neoform:26.1.2-1@zip} for NeoForge or
 *       {@code de.oceanlabs.mcp:mcp_config:...@zip} for Forge) out of
 *       the userdev {@code config.json}, resolves the zip, extracts
 *       its {@code patches/**} tree, and applies them against the raw
 *       {@code genGameSources} output. The result is a normalized
 *       source tree matching the baseline the loader's own patches
 *       were generated against (modifier rewrites like
 *       {@code private boolean isDown} → {@code boolean isDown}).</li>
 *   <li>{@code :extractLoaderPatches} / {@code :applyLoaderPatches}
 *       (Phase 1) — extracts the {@code patches/**} tree from the
 *       userdev JAR and applies them against the NeoForm-normalized
 *       source tree. Output is the patched-MC source tree the
 *       Phase 2 compile step will recompile.</li>
 * </ol>
 *
 * Phase 2 will add {@code :compileLoaderPatchedMc} +
 * {@code :applyLoaderAccessTransformers} and route NeoForge / Forge
 * {@code runtimeOnly} through the resulting patched-MC JAR.
 *
 * <h2>Cache scope (SPEC §5.20.2)</h2>
 *
 * Outputs land under per-Gradle-user-home so two consumer projects on
 * the same {@code (loader, loaderVer, mcVer)} triple share one
 * patched-MC artifact. The triple is encoded in the directory name so
 * a loader-version bump or MC-version bump doesn't quietly invalidate
 * a sibling that's still pinned.
 */
public final class LoaderPatchConfigurator implements Configurator {

    public static final String EXTRACT_LOADER_PATCHES_TASK = "extractLoaderPatches";
    public static final String APPLY_LOADER_PATCHES_TASK = "applyLoaderPatches";
    public static final String EXTRACT_NEOFORM_PATCHES_TASK = "extractNeoFormPatches";
    public static final String APPLY_NEOFORM_PATCHES_TASK = "applyNeoFormPatches";
    public static final String EXTRACT_LOADER_ATS_TASK = "extractLoaderAccessTransformers";
    public static final String APPLY_LOADER_ATS_TASK = "applyLoaderAccessTransformers";
    public static final String EXTRACT_BINPATCHES_TASK = "extractBinpatches";
    public static final String APPLY_BINPATCHES_TASK = "applyBinpatches";
    public static final String APPLY_BYTECODE_ATS_TASK = "applyBytecodeAccessTransformers";
    public static final String EXTRACT_FORGE_SAS_TASK = "extractForgeSidedAnnotationStrippers";
    public static final String APPLY_FORGE_SAS_TASK = "applyForgeSidedAnnotationStrippers";
    public static final String EXTRACT_SERVER_FROM_BUNDLE_TASK = "extractServerFromBundle";
    public static final String FORGE_MERGE_JARS_TASK = "forgeMergeMinecraftJars";

    /**
     * Per-Forge-loader Forge installertools configuration (the older
     * MinecraftForge {@code installertools}, separate from the
     * NeoForged-fork {@code installertools} on the root and the
     * loader-bytecode-AT path). Hosts {@code net.minecraftforge:
     * installertools:1.3.2:fatjar} for {@link ExtractServerFromBundleTask}'s
     * {@code bundler_extract} call.
     */
    private static final String FORGE_INSTALLERTOOLS_CONFIGURATION = "forgeInstallertools";
    private static final String FORGE_INSTALLERTOOLS_COORDINATES =
            "net.minecraftforge:installertools:1.3.2:fatjar";

    /**
     * Per-Forge-loader mergetool configuration. Hosts
     * {@code net.minecraftforge:mergetool:1.2.5:fatjar} for
     * {@link ForgeMergeMinecraftJarsTask}'s
     * {@code --inject false --keep-data} merge mode. Coord pinned to
     * match mcp_config's {@code merge} function verbatim — bumping to
     * a future version requires verifying Forge regenerates its
     * binpatches against the new tool's output.
     */
    private static final String FORGE_MERGETOOL_CONFIGURATION = "forgeMergetool";
    private static final String FORGE_MERGETOOL_COORDINATES =
            "net.minecraftforge:mergetool:1.2.5:fatjar";

    /** Configuration that resolves the binarypatcher CLI tool's fatjar. */
    private static final String BINARYPATCHER_CONFIGURATION = "binarypatcher";

    // NFRT pins net.minecraftforge:mergetool:1.1.7:fatjar for the
    // SAS pass, but its bundled ASM doesn't understand Java 25
    // class-file version 69; mergetool hasn't been refreshed for the
    // modern Java cadence (NeoForge has no `sass` field so they never
    // run it). Allay's ApplyForgeSidedAnnotationStrippersTask uses
    // its own ASM 9.8 transformation instead, so no mergetool
    // configuration / coord is needed.

    /**
     * Per-loader installertools configuration name + coord. The same
     * tool {@link GameArtifactConfigurator}'s root-project
     * {@code installertools} configuration resolves; we register a
     * parallel per-loader copy here because
     * {@link ApplyBytecodeAccessTransformersTask} runs from a loader
     * subproject and cross-project Configuration access trips
     * Gradle 9's CC guard. Coord pinned to match
     * {@link GameArtifactConfigurator}'s pin (bump in lockstep so the
     * tool version used for both merge and bytecode-AT passes stays
     * consistent).
     */
    private static final String INSTALLERTOOLS_CONFIGURATION = "installertoolsLoader";
    private static final String INSTALLERTOOLS_COORDINATES =
            "net.neoforged.installertools:installertools:4.0.16:fatjar";

    /**
     * Root-project configuration that resolves the JST CLI bundle. Idempotent
     * across loader subprojects (the first one creates it; subsequent ones
     * find it already in place).
     */
    private static final String JST_CONFIGURATION = "jst";

    /**
     * JST coordinate. Pinned to a 2.0.x release; this is NeoForged's
     * source-transformer tool the {@link ApplyLoaderAccessTransformersTask}
     * forks to apply ATs to source. Maven Central or NeoForged Maven
     * (both publish it). Bump when a 2.0.x release fixes a relevant
     * AT-application bug.
     */
    private static final String JST_COORDINATES = "net.neoforged.jst:jst-cli-bundle:2.0.8";

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public LoaderPatchConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        if (activeLoader != LoaderProfile.NEOFORGE && activeLoader != LoaderProfile.FORGE) {
            return;
        }

        String loaderId = activeLoader.id();
        String loaderVersion = properties.resolvedLoaderVersion().get();
        String mcVersion = properties.minecraftVersion.get();
        // Forge's userdev jar is published under the loader-coord MC
        // segment (e.g. 26.1) which can differ from the Mojang jar
        // version the consumer pins (e.g. 26.1.2 for binpatch
        // checksums). Phase 3.5.
        String loaderMcSegment = properties.loaderMcSegment.get();

        Path loaderCache = loaderCacheRoot(
                project.getGradle().getGradleUserHomeDir().toPath(), loaderId, loaderVersion, mcVersion);
        File loaderPatchesDir = loaderCache.resolve("patches").toFile();
        File loaderPatchedSrcDir = loaderCache.resolve("patched-src").toFile();
        File neoformPatchesDir = loaderCache.resolve("neoform-patches").toFile();
        File neoformPatchedSrcDir = loaderCache.resolve("neoform-patched-src").toFile();
        File loaderAtsDir = loaderCache.resolve("ats").toFile();
        File atPatchedSrcDir = loaderCache.resolve("at-patched-src").toFile();
        File binpatchesFile = loaderCache.resolve("binpatches.lzma").toFile();
        File binpatchedMcJar = loaderCache.resolve("binpatched-mc.jar").toFile();
        File runtimeMcJar = loaderCache.resolve("runtime-mc.jar").toFile();
        File sasDir = loaderCache.resolve("sas").toFile();
        File sasStrippedMcJar = loaderCache.resolve("sas-stripped-mc.jar").toFile();
        File unbundledServerJar = loaderCache.resolve("server-unbundled.jar").toFile();
        File forgeJoinedJar = loaderCache.resolve("forge-joined-mc.jar").toFile();

        // Per-loader-subproject JST configuration. Cross-project
        // Configuration access (registering JST on root and reading
        // it from a loader subproject) trips Gradle 9's
        // "configuration resolved without an exclusive lock" guard
        // at CC store time. Per-subproject is fine — Gradle's
        // module cache deduplicates the actual download/resolve
        // across N loader subprojects, so the cost is only the
        // configuration object itself.
        ensureJstConfiguration(project);

        // Userdev resolver. Same shape
        // CompilationConfigurator#addNeoForgeForgeUserdevLibraries uses
        // for reading the libs from the same JAR — non-transitive
        // detached configuration carrying `<launcher-coord>:userdev@jar`.
        String userdevCoord = activeLoader.launcherCoordinate(loaderVersion, loaderMcSegment) + ":userdev@jar";
        DependencyHandler deps = project.getDependencies();
        Configuration userdevResolver = project.getConfigurations()
                .detachedConfiguration(deps.create(userdevCoord));
        userdevResolver.setTransitive(false);
        Provider<File> userdevJarProvider = project.provider(() -> {
            Set<File> files = userdevResolver.getFiles();
            if (files.isEmpty()) {
                throw new IllegalStateException(
                        "Allay AL-046: userdev resolution returned no files for "
                                + userdevCoord + " — check loader_version + the loader's "
                                + "official Maven repo registration in CompilationConfigurator.");
            }
            return files.iterator().next();
        });

        // Phase 1: extract loader's own userdev patches.
        TaskProvider<ExtractLoaderPatchesTask> extractLoaderTask = project.getTasks().register(
                EXTRACT_LOADER_PATCHES_TASK, ExtractLoaderPatchesTask.class, task -> {
                    task.getUserdevJar().fileProvider(userdevJarProvider);
                    task.getOutputDirectory().fileValue(loaderPatchesDir);
                });

        // genGameSources lives on the root project (hoisted by
        // SourcesConfigurator). Look it up by name rather than re-deriving
        // — the per-Gradle-user-home output path lives inside the
        // GameCachePaths helper but the TaskProvider is the canonical
        // source for the source-jar location.
        TaskProvider<GenGameSourcesTask> genGameSources = project.getRootProject().getTasks()
                .named(HoistedTaskNames.forVersion("genGameSources", mcVersion),
                        GenGameSourcesTask.class);

        // Phase 1.6: read the `mcp` coord from userdev's config.json,
        // resolve the zip, extract its patches/**, apply them.
        // Result feeds into applyLoaderPatches below as the source dir
        // (replacing the direct genGameSources jar wiring that Phase 1
        // had before this configurator extension).
        Provider<String> neoformCoordProvider = project.getProviders().of(
                LoaderNormalizationZipCoordValueSource.class, spec ->
                        spec.parameters(p -> p.getUserdevJar().fileProvider(userdevJarProvider)));

        // Detached configuration that resolves the NeoForm zip lazily
        // at task time. The dep is created from the coord string the
        // userdev's config.json declares; if the userdev parsing fails
        // (returns null) we throw a useful error at task time rather
        // than at apply time, since at apply time the userdev jar may
        // not exist yet (cold cache).
        Configuration neoformResolver = project.getConfigurations()
                .detachedConfiguration();
        neoformResolver.setTransitive(false);
        // Defer dep registration until the coord is known. Use a
        // withDependencies block on the configuration so the dep gets
        // added when Gradle materializes the configuration.
        neoformResolver.getDependencies().addLater(project.provider(() -> {
            String coord = neoformCoordProvider.getOrNull();
            if (coord == null) {
                throw new IllegalStateException(
                        "Allay AL-046: could not read `mcp` coord from " + userdevCoord
                                + "'s config.json — the loader's userdev shape may be unexpected. "
                                + "Without the NeoForm/MCP normalization patches, loader patches "
                                + "won't apply against Vineflower output.");
            }
            return deps.create(coord);
        }));
        Provider<File> neoformZipProvider = project.provider(() -> {
            Set<File> files = neoformResolver.getFiles();
            if (files.isEmpty()) {
                throw new IllegalStateException(
                        "Allay AL-046: NeoForm/MCP zip resolution returned no files for "
                                + neoformCoordProvider.getOrElse("<unresolved>")
                                + " — check the loader's official Maven repo registration.");
            }
            return files.iterator().next();
        });

        TaskProvider<ExtractLoaderPatchesTask> extractNeoFormTask = project.getTasks().register(
                EXTRACT_NEOFORM_PATCHES_TASK, ExtractLoaderPatchesTask.class, task -> {
                    // ExtractLoaderPatchesTask is general "pull
                    // patches/**/*.java.patch out of a zip" — works for
                    // both userdev JARs and NeoForm zips (same internal
                    // tree shape, same `patches/` prefix).
                    task.getUserdevJar().fileProvider(neoformZipProvider);
                    task.getOutputDirectory().fileValue(neoformPatchesDir);
                });

        // Diagnostic knob: when -Pallay.loaderpatch.continueOnError=true
        // is on the CLI / gradle.properties, failed hunks log + skip
        // instead of aborting the build. Useful for measuring the
        // success rate of a patch set against the current pipeline
        // (e.g. "how many of the 156 NeoForm patches apply right now?")
        // without needing to fix each blocker before seeing the next.
        // Defaults false so the SPEC §5.20.3 "clean apply or build
        // fail" contract holds for normal runs.
        Provider<Boolean> continueOnError = project.getProviders()
                .gradleProperty("allay.loaderpatch.continueOnError")
                .map(Boolean::parseBoolean)
                .orElse(false);

        TaskProvider<ApplyLoaderPatchesTask> applyNeoFormTask = project.getTasks().register(
                APPLY_NEOFORM_PATCHES_TASK, ApplyLoaderPatchesTask.class, task -> {
                    task.getSourceJar().set(genGameSources.flatMap(GenGameSourcesTask::getSourcesJar));
                    task.getPatchesDirectory().set(
                            extractNeoFormTask.flatMap(ExtractLoaderPatchesTask::getOutputDirectory));
                    task.getDiagnosticContext().set(neoformCoordProvider.map(c ->
                            c + " (loader=" + loaderId + "@" + loaderVersion + ", MC " + mcVersion + ")"));
                    task.getOutputDirectory().fileValue(neoformPatchedSrcDir);
                    task.getContinueOnError().set(continueOnError);
                });

        // Phase 1.7: extract + apply the loader's source-level access
        // transformers between NeoForm normalization and the loader's
        // userdev patches. Without this step, ATs like
        // `default net.minecraft.client.KeyMapping isDown` never run,
        // and patch context lines that reflect AT-modified visibility
        // (e.g. `boolean isDown` rather than `private boolean isDown`)
        // fail to match Vineflower's untransformed output.
        TaskProvider<ExtractLoaderAccessTransformersTask> extractAtsTask = project.getTasks().register(
                EXTRACT_LOADER_ATS_TASK, ExtractLoaderAccessTransformersTask.class, task -> {
                    task.getUserdevJar().fileProvider(userdevJarProvider);
                    task.getOutputDirectory().fileValue(loaderAtsDir);
                });

        TaskProvider<ResolveGameLibrariesTask> resolveLibraries = project.getRootProject().getTasks()
                .named(HoistedTaskNames.forVersion("resolveGameLibraries", mcVersion),
                        ResolveGameLibrariesTask.class);
        Configuration jstConfig = project.getConfigurations().getByName(JST_CONFIGURATION);

        TaskProvider<ApplyLoaderAccessTransformersTask> applyAtsTask = project.getTasks().register(
                APPLY_LOADER_ATS_TASK, ApplyLoaderAccessTransformersTask.class, task -> {
                    task.getSourceDirectory().set(
                            applyNeoFormTask.flatMap(ApplyLoaderPatchesTask::getOutputDirectory));
                    task.getAtsDirectory().set(
                            extractAtsTask.flatMap(ExtractLoaderAccessTransformersTask::getOutputDirectory));
                    task.getLibraryJars().from(resolveLibraries.map(t ->
                            t.getLibrariesDirectory().get().getAsFileTree()
                                    .matching(s -> s.include("**/*.jar"))));
                    task.getJstClasspath().from(jstConfig);
                    task.getOutputDirectory().fileValue(atPatchedSrcDir);
                });

        project.getTasks().register(
                APPLY_LOADER_PATCHES_TASK, ApplyLoaderPatchesTask.class, task -> {
                    // Read the AT-applied tree (output of
                    // applyLoaderAccessTransformers) rather than the
                    // raw NeoForm-normalized tree. AT-modified
                    // visibility is what makes the loader's userdev
                    // patches' context lines match.
                    task.getSourceDirectory().set(
                            applyAtsTask.flatMap(ApplyLoaderAccessTransformersTask::getOutputDirectory));
                    task.getPatchesDirectory().set(
                            extractLoaderTask.flatMap(ExtractLoaderPatchesTask::getOutputDirectory));
                    task.getDiagnosticContext().set(loaderId + "@" + loaderVersion + ", MC " + mcVersion);
                    task.getOutputDirectory().fileValue(loaderPatchedSrcDir);
                    task.getContinueOnError().set(continueOnError);
                });

        // ── Phase 2a/2b: runtime / launch pipeline ───────────────────────
        // Read the binpatcher coord + args + binpatches path out of
        // userdev's config.json, resolve the binpatcher tool lazily
        // (mirror of how the NeoForm zip is resolved), extract +
        // apply the binary patches against the unpatched merged MC
        // jar. Output is the runtime-ready binpatched MC jar. The
        // Phase 2c bytecode-AT step + Phase 2d runtimeOnly wiring
        // sit downstream of this.
        Provider<LoaderBinpatcherConfigValueSource.Result> binpatcherConfigProvider =
                project.getProviders().of(
                        LoaderBinpatcherConfigValueSource.class, spec ->
                                spec.parameters(p -> p.getUserdevJar().fileProvider(userdevJarProvider)));

        ensureBinarypatcherConfiguration(project);
        Configuration binarypatcherConfig = project.getConfigurations()
                .getByName(BINARYPATCHER_CONFIGURATION);
        // Dep is registered lazily: the binarypatcher coord is what
        // userdev's config.json declares, which we don't know until
        // task time on cold cache. addLater defers dep creation until
        // the configuration is materialized. Mirror of the NeoForm
        // resolver pattern earlier in this file.
        binarypatcherConfig.getDependencies().addLater(project.provider(() -> {
            LoaderBinpatcherConfigValueSource.Result cfg = binpatcherConfigProvider.getOrNull();
            if (cfg == null) {
                throw new IllegalStateException(
                        "Allay AL-046: could not read `binpatcher.version` coord from " + userdevCoord
                                + "'s config.json — without it the binpatch pipeline can't resolve "
                                + "the tool to run.");
            }
            return deps.create(cfg.binpatcherCoord());
        }));

        TaskProvider<ExtractBinpatchesTask> extractBinpatchesTask = project.getTasks().register(
                EXTRACT_BINPATCHES_TASK, ExtractBinpatchesTask.class, task -> {
                    task.getUserdevJar().fileProvider(userdevJarProvider);
                    task.getEntryPath().set(binpatcherConfigProvider.map(
                            LoaderBinpatcherConfigValueSource.Result::binpatchesPath));
                    task.getOutputFile().fileValue(binpatchesFile);
                });

        // Merged client+server jar from MergeMinecraftJarsTask
        // (root-hoisted by GameArtifactConfigurator). Read via
        // named() lookup on root for the same pattern genGameSources
        // uses; same CC-safety reasoning.
        TaskProvider<MergeMinecraftJarsTask> mergeJars = project.getRootProject().getTasks()
                .named(HoistedTaskNames.forVersion("mergeMinecraftJars", mcVersion),
                        MergeMinecraftJarsTask.class);

        // ── Phase 3.6: SAS (Forge-only, no-op for NeoForge) ─────────────
        // Forge's userdev declares a `sass` array of .sas files; the
        // mergetool --strip pass on the joined jar transforms class
        // bytecode in ways that change checksums, and Forge's
        // binpatches are generated against the SAS-transformed
        // checksums. NeoForge has no `sass` field → empty entry list
        // → extract task writes nothing → apply task fast-paths to
        // jar-copy. No configurator-level loader gating needed.
        Provider<List<String>> sasEntryPaths = project.getProviders().of(
                LoaderSideAnnotationStrippersValueSource.class, spec ->
                        spec.parameters(p -> p.getUserdevJar().fileProvider(userdevJarProvider)));

        TaskProvider<ExtractForgeSidedAnnotationStrippersTask> extractSasTask = project.getTasks().register(
                EXTRACT_FORGE_SAS_TASK, ExtractForgeSidedAnnotationStrippersTask.class, task -> {
                    task.getUserdevJar().fileProvider(userdevJarProvider);
                    task.getEntryPaths().set(sasEntryPaths);
                    task.getOutputDirectory().fileValue(sasDir);
                });

        // ── Phase 3.7: Forge-only merge chain ─────────────────────────────
        // For Forge subprojects, replace the installertools-based
        // `mergeMinecraftJars` (NeoForge's path, which stamps @OnlyIn
        // on every sided class) with NFRT's actual Forge merge tools:
        // installertools 1.3.2 `bundler_extract` (unwrap Mojang's
        // bundled server.jar) → mergetool 1.2.5 with `--inject false
        // --keep-data` (the merge mode that produces the bytecode
        // baseline Forge's binpatches checksum-match against). Phase
        // 3.6's `stripAllSideAnnotations` hack was a stepping stone;
        // it's left wired here as `false` because mergetool already
        // produces no-@OnlyIn output, so the SAS step's only job is
        // the listed-classes strip — and Forge 26.1-62.0.9's single
        // SAS entry (LanServerPinger) already lacks @OnlyIn under
        // mergetool merge, so the strip is effectively a no-op.
        TaskProvider<?> forgeMergeTaskProvider;
        if (activeLoader == LoaderProfile.FORGE) {
            ensureForgeInstallertoolsConfiguration(project);
            ensureForgeMergetoolConfiguration(project);
            Configuration forgeInstallertoolsConfig = project.getConfigurations()
                    .getByName(FORGE_INSTALLERTOOLS_CONFIGURATION);
            Configuration forgeMergetoolConfig = project.getConfigurations()
                    .getByName(FORGE_MERGETOOL_CONFIGURATION);

            TaskProvider<FetchGameJarsTask> fetchGameJarsTask =
                    project.getRootProject().getTasks().named(
                            HoistedTaskNames.forVersion("fetchGameJars", mcVersion),
                            FetchGameJarsTask.class);

            TaskProvider<ExtractServerFromBundleTask> extractServerTask = project.getTasks().register(
                    EXTRACT_SERVER_FROM_BUNDLE_TASK, ExtractServerFromBundleTask.class, task -> {
                        task.getBundledServerJar().set(
                                fetchGameJarsTask.flatMap(FetchGameJarsTask::getServerJarFile));
                        task.getInstallertoolsClasspath().from(forgeInstallertoolsConfig);
                        task.getUnbundledServerJar().fileValue(unbundledServerJar);
                    });

            forgeMergeTaskProvider = project.getTasks().register(
                    FORGE_MERGE_JARS_TASK, ForgeMergeMinecraftJarsTask.class, task -> {
                        task.getClientJar().set(
                                fetchGameJarsTask.flatMap(FetchGameJarsTask::getClientJarFile));
                        task.getUnbundledServerJar().set(
                                extractServerTask.flatMap(ExtractServerFromBundleTask::getUnbundledServerJar));
                        task.getAnnotationVersion().set(loaderMcSegment);
                        task.getMergetoolClasspath().from(forgeMergetoolConfig);
                        task.getOutputJar().fileValue(forgeJoinedJar);
                    });
        } else {
            forgeMergeTaskProvider = null;
        }

        // Provider that resolves to the right joined-jar source for
        // the current loader. Forge: forgeMergeMinecraftJars (mergetool
        // --inject=false). NeoForge / Fabric / Quilt: the root
        // installertools mergeMinecraftJars.
        Provider<org.gradle.api.file.RegularFile> joinedJarProvider;
        if (activeLoader == LoaderProfile.FORGE) {
            @SuppressWarnings("unchecked")
            TaskProvider<ForgeMergeMinecraftJarsTask> typed =
                    (TaskProvider<ForgeMergeMinecraftJarsTask>) forgeMergeTaskProvider;
            joinedJarProvider = typed.flatMap(ForgeMergeMinecraftJarsTask::getOutputJar);
        } else {
            joinedJarProvider = mergeJars.flatMap(MergeMinecraftJarsTask::getJoinedJar);
        }

        TaskProvider<ApplyForgeSidedAnnotationStrippersTask> applySasTask = project.getTasks().register(
                APPLY_FORGE_SAS_TASK, ApplyForgeSidedAnnotationStrippersTask.class, task -> {
                    task.getInputJar().set(joinedJarProvider);
                    task.getSasDirectory().set(
                            extractSasTask.flatMap(ExtractForgeSidedAnnotationStrippersTask::getOutputDirectory));
                    // Phase 3.7 retires the Phase 3.6 strip-all hack:
                    // mergetool --inject=false already produces a
                    // no-@OnlyIn baseline for Forge, so the SAS task
                    // only needs the listed-classes strip (which
                    // mostly no-ops at this point — see comment above).
                    task.getStripAllSideAnnotations().set(false);
                    task.getOutputJar().fileValue(sasStrippedMcJar);
                });

        TaskProvider<ApplyBinpatchesTask> applyBinpatchesTask = project.getTasks().register(
                APPLY_BINPATCHES_TASK, ApplyBinpatchesTask.class, task -> {
                    // Read the SAS-stripped jar (no-op pass-through
                    // for NeoForge) rather than the raw merged jar.
                    // Phase 3.6.
                    task.getCleanJar().set(
                            applySasTask.flatMap(ApplyForgeSidedAnnotationStrippersTask::getOutputJar));
                    task.getPatchesFile().set(
                            extractBinpatchesTask.flatMap(ExtractBinpatchesTask::getOutputFile));
                    task.getArgs().set(binpatcherConfigProvider.map(
                            LoaderBinpatcherConfigValueSource.Result::args));
                    task.getBinarypatcherClasspath().from(binarypatcherConfig);
                    task.getOutputJar().fileValue(binpatchedMcJar);
                });

        // ── Phase 2c: bytecode-level access-transformer pass ─────────────
        // Same installertools PROCESS_MINECRAFT_JAR task we use for
        // merging client+server, but in `--access-transformer` mode.
        // Per-loader installertools configuration so the loader
        // subproject can resolve it without cross-project CC issues.
        ensureInstallertoolsConfiguration(project);
        Configuration installertoolsConfig = project.getConfigurations()
                .getByName(INSTALLERTOOLS_CONFIGURATION);

        TaskProvider<ApplyBytecodeAccessTransformersTask> applyBytecodeAtsTask = project.getTasks().register(
                APPLY_BYTECODE_ATS_TASK, ApplyBytecodeAccessTransformersTask.class, task -> {
                    task.getInputJar().set(
                            applyBinpatchesTask.flatMap(ApplyBinpatchesTask::getOutputJar));
                    task.getAtsDirectory().set(
                            extractAtsTask.flatMap(ExtractLoaderAccessTransformersTask::getOutputDirectory));
                    task.getInstallertoolsClasspath().from(installertoolsConfig);
                    task.getOutputJar().fileValue(runtimeMcJar);
                });

        // ── Phase 2d: rewire `patchClientJarForLaunch` input ────────────
        // LaunchPatchConfigurator (AL-040, runs earlier in the apply
        // chain) registered the NeoForge `patchClientJarForLaunch`
        // task with `fetchGameJars`'s raw Mojang client.jar as input.
        // That made sense before Phase 2 existed — the task injects
        // META-INF/neoforge.mods.toml + a Minecraft-Dists manifest
        // attribute + strips MOJANGCS signature blocks on whatever
        // jar it receives, and pre-Phase 2 the raw jar was the only
        // candidate for runtimeOnly.
        //
        // Now Phase 2's binpatched+AT'd runtime-mc.jar is the right
        // input — the sentinel injection still needs to happen so
        // NeoForge's GameLocator recognises the runtime jar at dev
        // launch, but it needs to land on the FULLY PATCHED bytecode,
        // not the raw Mojang bytes. Use a lazy configure() to
        // overwrite the rawClientJar property — last-write-wins on
        // Gradle Properties means this supersedes
        // LaunchPatchConfigurator's earlier wiring.
        //
        // GameArtifactConfigurator's NeoForge afterEvaluate
        // (`patchClientJarForLaunch.flatMap(...)::getPatchedJar` →
        // runtimeOnly) is unchanged — same task name, same output
        // property, just a different upstream input.
        //
        // Per-loader override target — both branches use the same
        // PatchClientJarForLaunchTask CLASS but different task NAMES
        // (NeoForge: sentinel-injected runtime jar; Forge: renamed
        // `client-extra-` jar). The shared task class supports both
        // shapes via its sentinel + filename properties — only the
        // input wiring differs from Phase-1 to Phase-2.
        String launchPatchTaskName = activeLoader == LoaderProfile.NEOFORGE
                ? LaunchPatchConfigurator.PATCH_CLIENT_JAR_FOR_LAUNCH_TASK
                : LaunchPatchConfigurator.PRODUCE_CLIENT_EXTRA_FOR_FORGE_TASK;
        project.getTasks().named(launchPatchTaskName, PatchClientJarForLaunchTask.class)
                .configure(task -> {
                    task.getRawClientJar().set(
                            applyBytecodeAtsTask.flatMap(ApplyBytecodeAccessTransformersTask::getOutputJar));
                });
    }

    /**
     * Idempotent registration of the {@code installertoolsLoader}
     * Configuration on the loader subproject. Mirror of
     * {@link GameArtifactConfigurator#ensureInstallertoolsConfiguration}
     * but per-loader (cross-project Configuration access for resolved
     * artifacts trips Gradle 9's CC guard from a subproject context).
     * Gradle's module-download cache deduplicates the actual artifact
     * across N loader subprojects + the root project's parallel
     * registration, so the per-subproject cost is just the
     * Configuration bookkeeping.
     */
    private static void ensureInstallertoolsConfiguration(Project loaderProject) {
        if (loaderProject.getConfigurations().findByName(INSTALLERTOOLS_CONFIGURATION) != null) {
            return;
        }
        loaderProject.getConfigurations().create(INSTALLERTOOLS_CONFIGURATION, cfg -> {
            cfg.setCanBeConsumed(false);
            cfg.setCanBeResolved(true);
            cfg.setTransitive(false);
            cfg.setDescription(
                    "Installertools fatjar classpath for `applyBytecodeAccessTransformers` "
                            + "(AL-046 Phase 2c). Same tool MergeMinecraftJarsTask uses, but "
                            + "invoked in `--access-transformer` mode on the binpatched MC jar.");
        });
        loaderProject.getDependencies().add(INSTALLERTOOLS_CONFIGURATION, INSTALLERTOOLS_COORDINATES);
    }

    /**
     * Idempotent registration of the {@code binarypatcher} Configuration
     * on the loader subproject. The coord that resolves through this
     * config comes from userdev's {@code binpatcher.version} field; it's
     * registered lazily via {@code addLater} so the userdev jar can be
     * cold-cache at apply time without breaking config-cache storage.
     *
     * <p>{@code transitive=false} because the {@code :fatjar} classifier
     * bundles every transitive dep the binarypatcher tool needs (LZMA,
     * XDelta, srgutils, jopt-simple). Same posture as the
     * {@code installertools} configuration in
     * {@link GameArtifactConfigurator}.
     */
    private static void ensureBinarypatcherConfiguration(Project loaderProject) {
        if (loaderProject.getConfigurations().findByName(BINARYPATCHER_CONFIGURATION) != null) {
            return;
        }
        loaderProject.getConfigurations().create(BINARYPATCHER_CONFIGURATION, cfg -> {
            cfg.setCanBeConsumed(false);
            cfg.setCanBeResolved(true);
            cfg.setTransitive(false);
            cfg.setDescription(
                    "Binarypatcher CLI classpath for `applyBinpatches` (AL-046 Phase 2b). "
                            + "The coord (typically net.neoforged.installertools:binarypatcher:V:fatjar) "
                            + "is read from the loader userdev's config.json at task time.");
        });
    }

    /**
     * Per-Forge-loader Forge-installertools configuration (separate
     * from the NeoForged-fork {@code installertools} on root and
     * {@code installertoolsLoader} per-loader — those are 4.0.x).
     * This is the legacy MinecraftForge 1.3.2 fatjar with the
     * {@code bundler_extract} mode {@link ExtractServerFromBundleTask}
     * needs for unwrapping Mojang's modern bundled server.jar.
     */
    private static void ensureForgeInstallertoolsConfiguration(Project loaderProject) {
        if (loaderProject.getConfigurations().findByName(FORGE_INSTALLERTOOLS_CONFIGURATION) != null) {
            return;
        }
        loaderProject.getConfigurations().create(FORGE_INSTALLERTOOLS_CONFIGURATION, cfg -> {
            cfg.setCanBeConsumed(false);
            cfg.setCanBeResolved(true);
            cfg.setTransitive(false);
            cfg.setDescription(
                    "MinecraftForge installertools fatjar classpath for `extractServerFromBundle` "
                            + "(AL-046 Phase 3.7, Forge-only).");
        });
        loaderProject.getDependencies().add(FORGE_INSTALLERTOOLS_CONFIGURATION,
                FORGE_INSTALLERTOOLS_COORDINATES);
    }

    /**
     * Per-Forge-loader Forge-mergetool configuration. Hosts
     * {@code net.minecraftforge:mergetool:1.2.5:fatjar} for
     * {@link ForgeMergeMinecraftJarsTask}'s --inject=false merge.
     */
    private static void ensureForgeMergetoolConfiguration(Project loaderProject) {
        if (loaderProject.getConfigurations().findByName(FORGE_MERGETOOL_CONFIGURATION) != null) {
            return;
        }
        loaderProject.getConfigurations().create(FORGE_MERGETOOL_CONFIGURATION, cfg -> {
            cfg.setCanBeConsumed(false);
            cfg.setCanBeResolved(true);
            cfg.setTransitive(false);
            cfg.setDescription(
                    "Forge mergetool fatjar classpath for `forgeMergeMinecraftJars` "
                            + "(AL-046 Phase 3.7, Forge-only). Pinned to NFRT's mcp_config version.");
        });
        loaderProject.getDependencies().add(FORGE_MERGETOOL_CONFIGURATION,
                FORGE_MERGETOOL_COORDINATES);
    }


    /**
     * Idempotent registration of the {@code jst} Configuration on the
     * given loader subproject. {@link ApplyLoaderAccessTransformersTask}
     * resolves its forked-JVM classpath from this configuration.
     *
     * <p>Per-loader-subproject rather than root-hoisted: cross-project
     * Configuration access (registering on root, reading from a
     * subproject) trips Gradle 9's CC "configuration resolved without
     * an exclusive lock" guard. Per-subproject registration is fine
     * because Gradle's module-download cache deduplicates the actual
     * artifact across N loader subprojects — the per-subproject cost
     * is just the Configuration object.
     *
     * <p>Repository registration for {@code net.neoforged.jst} group
     * lives in {@link SourcesConfigurator#ensureVineflowerConfiguration(Project)}
     * — that configurator's NeoForged Maven repo (registered on root)
     * is keyed {@code includeGroupAndSubgroups("net.neoforged")} so it
     * resolves vineflower-plugins, installertools, and JST through one
     * shared repo registration. Loader subprojects inherit root
     * repositories by default, so JST resolves through the same shared
     * repo from per-loader configurations.
     */
    private static void ensureJstConfiguration(Project loaderProject) {
        if (loaderProject.getConfigurations().findByName(JST_CONFIGURATION) != null) {
            return;
        }
        loaderProject.getConfigurations().create(JST_CONFIGURATION, cfg -> {
            cfg.setCanBeConsumed(false);
            cfg.setCanBeResolved(true);
            cfg.setDescription(
                    "JST CLI classpath for `applyLoaderAccessTransformers` (AL-046 Phase 1.7). "
                            + "Resolves at task time so JST's IntelliJ-Community-shaded deps stay "
                            + "off the plugin's own runtime classpath and the consumer's compile "
                            + "classpath.");
        });
        loaderProject.getDependencies().add(JST_CONFIGURATION, JST_COORDINATES);
    }

    /**
     * Convenience accessor for the per-loader cache root. Phase 2's
     * compile + AT tasks will share the same directory layout, so the
     * helper lives here for them to reuse.
     */
    public static Path loaderCacheRoot(Path gradleUserHome, String loaderId, String loaderVer, String mcVer) {
        return gradleUserHome.resolve("caches/allay/loader")
                .resolve(loaderId)
                .resolve(loaderVer + "-mc" + mcVer);
    }

    /**
     * Reference to the game-cache helper so the import stays live —
     * the Phase 2 compile task will read decompiled-source paths via
     * this and the comment serves as a forward-reference until the
     * code lands.
     */
    @SuppressWarnings("unused")
    private static GameCachePaths gameCachePathsAt(Path root) {
        return GameCachePaths.under(root);
    }
}
