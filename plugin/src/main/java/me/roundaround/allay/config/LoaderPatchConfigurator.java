package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.game.HoistedTaskNames;
import me.roundaround.allay.game.ResolveGameLibrariesTask;
import me.roundaround.allay.loaderpatch.ApplyLoaderAccessTransformersTask;
import me.roundaround.allay.loaderpatch.ApplyLoaderPatchesTask;
import me.roundaround.allay.loaderpatch.ExtractLoaderAccessTransformersTask;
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
 * Wires the SPEC §5.20 source-patch pipeline for NeoForge / Forge
 * subprojects. Output is a per-loader patched .java tree consumed by
 * the IDE for source-attach; the binary classpath the loader actually
 * runs against comes from the production install (see
 * {@link LoaderInstallConfigurator}).
 *
 * <h2>Pipeline shape</h2>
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
 *               extractLoaderAccessTransformers (userdev `ats/`)
 *                                                            │
 *                                                            ▼
 *                                  applyLoaderAccessTransformers (JST)
 *                                                            │
 *               extractLoaderPatches (from userdev jar)      │
 *                                                            ▼
 *                                            applyLoaderPatches
 *                                                            │
 *                                                            ▼
 *                                       patched-MC source tree
 * </pre>
 *
 * <ol>
 *   <li>{@code :extractNeoFormPatches} / {@code :applyNeoFormPatches}
 *       — pulls the {@code mcp} coord (e.g.
 *       {@code net.neoforged:neoform:26.1.2-1@zip} for NeoForge or
 *       {@code de.oceanlabs.mcp:mcp_config:...@zip} for Forge) out of
 *       the userdev {@code config.json}, resolves the zip, extracts
 *       its {@code patches/**} tree, and applies them against the raw
 *       {@code genGameSources} output. The result is a normalized
 *       source tree matching the baseline the loader's own patches
 *       were generated against (modifier rewrites like
 *       {@code private boolean isDown} → {@code boolean isDown}).</li>
 *   <li>{@code :extractLoaderAccessTransformers} /
 *       {@code :applyLoaderAccessTransformers} — extracts the
 *       {@code ats/*.cfg} files from the userdev JAR and runs JST
 *       (NeoForged's source-transformer tool) over the NeoForm-
 *       normalized tree to apply the loader's access transformers
 *       to source.</li>
 *   <li>{@code :extractLoaderPatches} / {@code :applyLoaderPatches}
 *       — extracts the {@code patches/**} tree from the userdev JAR
 *       and applies them against the AT-modified tree. Output is the
 *       patched-MC source tree the IDE attaches as source.</li>
 * </ol>
 *
 * <h2>Cache scope</h2>
 *
 * Outputs land under {@code <gradleUserHome>/caches/allay/loader/}
 * so two consumer projects on the same {@code (loader, loaderVer,
 * mcVer)} triple share one patched-MC source tree. The triple is
 * encoded in the directory name so a loader-version bump or
 * MC-version bump doesn't quietly invalidate a sibling that's still
 * pinned.
 */
public final class LoaderPatchConfigurator implements Configurator {

    public static final String EXTRACT_LOADER_PATCHES_TASK = "extractLoaderPatches";
    public static final String APPLY_LOADER_PATCHES_TASK = "applyLoaderPatches";
    public static final String EXTRACT_NEOFORM_PATCHES_TASK = "extractNeoFormPatches";
    public static final String APPLY_NEOFORM_PATCHES_TASK = "applyNeoFormPatches";
    public static final String EXTRACT_LOADER_ATS_TASK = "extractLoaderAccessTransformers";
    public static final String APPLY_LOADER_ATS_TASK = "applyLoaderAccessTransformers";

    /**
     * Root-project configuration that resolves the JST CLI bundle. Idempotent
     * across loader subprojects (the first one creates it; subsequent ones
     * find it already in place).
     */
    private static final String JST_CONFIGURATION = "jst";

    /**
     * JST coordinate. NeoForged's source-transformer tool that
     * {@link ApplyLoaderAccessTransformersTask} forks to apply ATs to
     * source. Bump when a 2.0.x release fixes a relevant AT-application
     * bug.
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
        // checksums).
        String loaderMcSegment = properties.loaderMcSegment.get();

        Path loaderCache = loaderCacheRoot(
                project.getGradle().getGradleUserHomeDir().toPath(), loaderId, loaderVersion, mcVersion);
        File loaderPatchesDir = loaderCache.resolve("patches").toFile();
        File loaderPatchedSrcDir = loaderCache.resolve("patched-src").toFile();
        File neoformPatchesDir = loaderCache.resolve("neoform-patches").toFile();
        File neoformPatchedSrcDir = loaderCache.resolve("neoform-patched-src").toFile();
        File loaderAtsDir = loaderCache.resolve("ats").toFile();
        File atPatchedSrcDir = loaderCache.resolve("at-patched-src").toFile();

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
                        "Allay: userdev resolution returned no files for "
                                + userdevCoord + " — check loader_version + the loader's "
                                + "official Maven repo registration in CompilationConfigurator.");
            }
            return files.iterator().next();
        });

        // extract loader's own userdev patches.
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

        // read the `mcp` coord from userdev's config.json,
        // resolve the zip, extract its patches/**, apply them.
        // Result feeds into applyLoaderPatches below as the source dir
        //.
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
                        "Allay: could not read `mcp` coord from " + userdevCoord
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
                        "Allay: NeoForm/MCP zip resolution returned no files for "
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

        // extract + apply the loader's source-level access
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
                    "JST CLI classpath for `applyLoaderAccessTransformers`. "
                            + "Resolves at task time so JST's IntelliJ-Community-shaded deps stay "
                            + "off the plugin's own runtime classpath and the consumer's compile "
                            + "classpath.");
        });
        loaderProject.getDependencies().add(JST_CONFIGURATION, JST_COORDINATES);
    }

    /**
     * Per-loader cache root for source-pipeline intermediate trees.
     * Public so sibling configurators can resolve the same directory
     * shape without recomputing it.
     */
    public static Path loaderCacheRoot(Path gradleUserHome, String loaderId, String loaderVer, String mcVer) {
        return gradleUserHome.resolve("caches/allay/loader")
                .resolve(loaderId)
                .resolve(loaderVer + "-mc" + mcVer);
    }
}
