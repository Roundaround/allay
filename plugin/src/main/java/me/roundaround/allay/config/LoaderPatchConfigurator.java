package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.game.GameCachePaths;
import me.roundaround.allay.loaderpatch.ApplyLoaderPatchesTask;
import me.roundaround.allay.loaderpatch.ExtractLoaderPatchesTask;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.sources.GenGameSourcesTask;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.tasks.TaskProvider;

import java.io.File;
import java.nio.file.Path;
import java.util.Set;

/**
 * Wires the SPEC §5.20 / AL-046 loader source-patch pipeline for
 * NeoForge and Forge subprojects.
 *
 * <h2>Phase 1 (this commit): extract + apply.</h2>
 *
 * Registers two tasks per loader subproject:
 *
 * <ol>
 *   <li>{@code :extractLoaderPatches} — pull the
 *       {@code patches/**}{@code /*.java.patch} tree out of the resolved
 *       userdev JAR into
 *       {@code <gradleUserHome>/caches/allay/loader/{loaderId}/{loaderVer}-mc{mcVer}/patches/}.</li>
 *   <li>{@code :applyLoaderPatches} — apply each patch against the
 *       AL-011 decompiled MC sources, writing a flat patched-source
 *       tree to {@code <loaderCache>/patched-src/}. Hunk failures fail
 *       the build per SPEC §5.20.3.</li>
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
 *
 * <h2>Why per-loader-subproject registration (not root-hoisted)</h2>
 *
 * Each loader subproject has a different {@code (loaderId, loaderVer)}
 * pair, so the outputs are unique by construction. Hoisting onto the
 * root the way {@link GameArtifactConfigurator} does {@code fetchGameJars}
 * is unnecessary here and would force a single-loader-per-build constraint
 * the rest of Allay's multi-loader architecture deliberately avoids.
 */
public final class LoaderPatchConfigurator implements Configurator {

    public static final String EXTRACT_LOADER_PATCHES_TASK = "extractLoaderPatches";
    public static final String APPLY_LOADER_PATCHES_TASK = "applyLoaderPatches";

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

        Path loaderCache = project.getGradle().getGradleUserHomeDir().toPath()
                .resolve("caches/allay/loader")
                .resolve(loaderId)
                .resolve(loaderVersion + "-mc" + mcVersion);
        File patchesDir = loaderCache.resolve("patches").toFile();
        File patchedSrcDir = loaderCache.resolve("patched-src").toFile();

        // Userdev artifact resolution mirrors the shape
        // CompilationConfigurator#addNeoForgeForgeUserdevLibraries uses
        // for the same JAR — a non-transitive detached configuration
        // carrying `<launcher-coord>:userdev@jar`. We resolve it again
        // here rather than threading the file in from the compile-side
        // configurator because that side's resolver lives inside a
        // ValueSource and isn't directly exposed as a TaskProvider /
        // FileProperty.
        String userdevCoord = activeLoader.launcherCoordinate(loaderVersion, mcVersion) + ":userdev@jar";
        DependencyHandler deps = project.getDependencies();
        Configuration userdevResolver = project.getConfigurations()
                .detachedConfiguration(deps.create(userdevCoord));
        userdevResolver.setTransitive(false);

        TaskProvider<ExtractLoaderPatchesTask> extractTask = project.getTasks().register(
                EXTRACT_LOADER_PATCHES_TASK, ExtractLoaderPatchesTask.class, task -> {
                    task.getUserdevJar().fileProvider(project.provider(() -> {
                        Set<File> files = userdevResolver.getFiles();
                        if (files.isEmpty()) {
                            throw new IllegalStateException(
                                    "Allay AL-046: userdev resolution returned no files for "
                                            + userdevCoord + " — check loader_version + the loader's "
                                            + "official Maven repo registration in CompilationConfigurator.");
                        }
                        return files.iterator().next();
                    }));
                    task.getOutputDirectory().fileValue(patchesDir);
                });

        // genGameSources lives on the root project (hoisted by
        // SourcesConfigurator). Look it up by name rather than re-deriving
        // — the per-Gradle-user-home output path lives inside the
        // GameCachePaths helper but the TaskProvider is the canonical
        // source for the source-jar location.
        TaskProvider<GenGameSourcesTask> genGameSources = project.getRootProject().getTasks()
                .named("genGameSources", GenGameSourcesTask.class);

        project.getTasks().register(
                APPLY_LOADER_PATCHES_TASK, ApplyLoaderPatchesTask.class, task -> {
                    task.getRawSourcesJar().set(genGameSources.flatMap(GenGameSourcesTask::getSourcesJar));
                    task.getPatchesDirectory().set(
                            extractTask.flatMap(ExtractLoaderPatchesTask::getOutputDirectory));
                    task.getLoaderId().set(loaderId);
                    task.getLoaderVersion().set(loaderVersion);
                    task.getMinecraftVersion().set(mcVersion);
                    task.getOutputDirectory().fileValue(patchedSrcDir);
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
