package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.loaderpatch.ApplyLoaderPatchesTask;
import me.roundaround.allay.loaderpatch.ExtractLoaderPatchesTask;
import me.roundaround.allay.properties.LoaderNormalizationZipCoordValueSource;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.sources.GenGameSourcesTask;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.TaskProvider;

import java.io.File;
import java.nio.file.Path;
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

        Path loaderCache = loaderCacheRoot(
                project.getGradle().getGradleUserHomeDir().toPath(), loaderId, loaderVersion, mcVersion);
        File loaderPatchesDir = loaderCache.resolve("patches").toFile();
        File loaderPatchedSrcDir = loaderCache.resolve("patched-src").toFile();
        File neoformPatchesDir = loaderCache.resolve("neoform-patches").toFile();
        File neoformPatchedSrcDir = loaderCache.resolve("neoform-patched-src").toFile();

        // Userdev resolver. Same shape
        // CompilationConfigurator#addNeoForgeForgeUserdevLibraries uses
        // for reading the libs from the same JAR — non-transitive
        // detached configuration carrying `<launcher-coord>:userdev@jar`.
        String userdevCoord = activeLoader.launcherCoordinate(loaderVersion, mcVersion) + ":userdev@jar";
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
                .named("genGameSources", GenGameSourcesTask.class);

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

        project.getTasks().register(
                APPLY_LOADER_PATCHES_TASK, ApplyLoaderPatchesTask.class, task -> {
                    // Read the NeoForm-normalized source tree (a
                    // directory) rather than the raw genGameSources jar.
                    // The intermediate normalization is what makes
                    // loader patches' context lines (which assume
                    // NeoForm-rewritten modifiers) actually match.
                    task.getSourceDirectory().set(
                            applyNeoFormTask.flatMap(ApplyLoaderPatchesTask::getOutputDirectory));
                    task.getPatchesDirectory().set(
                            extractLoaderTask.flatMap(ExtractLoaderPatchesTask::getOutputDirectory));
                    task.getDiagnosticContext().set(loaderId + "@" + loaderVersion + ", MC " + mcVersion);
                    task.getOutputDirectory().fileValue(loaderPatchedSrcDir);
                    task.getContinueOnError().set(continueOnError);
                });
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
