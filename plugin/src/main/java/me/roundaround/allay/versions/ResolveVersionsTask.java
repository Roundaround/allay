package me.roundaround.allay.versions;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.options.Option;

import java.nio.file.Path;
import java.time.Instant;

/**
 * AL-010 half 2: maintainer-invoked Gradle task that fetches the
 * latest stable per-MC versions from the canonical mavens + the Fabric
 * meta API and writes them to the per-user version cache.
 *
 * <p>Usage:
 * <pre>{@code
 *   ./gradlew :allayResolveVersions
 *   # or override the MC version on the command line:
 *   ./gradlew :allayResolveVersions --mc 26.2
 * }</pre>
 *
 * <p>Default MC version comes from the project's {@code minecraft_version}
 * property (the same property the rest of Allay reads); the
 * {@code --mc} CLI flag overrides it so a maintainer can pre-populate
 * the cache for an upcoming MC release without changing the project's
 * properties file. Empty / unset on both sides → task fails with an
 * actionable message.
 *
 * <p>Output: writes
 * {@code {gradleUserHome}/caches/allay/versions/{minecraftVersion}.json}.
 * On a fresh re-run for the same MC version the file is overwritten —
 * the cache is a curated snapshot, not an append-only log. Per-source
 * failures (HTTP error, no matching version) log a warning and leave
 * that field {@code null} in the cache file; the resolver merges with
 * the static table, falling back per-field, so a partial cache still
 * has value.
 *
 * <p>Not registered as a normal build task — runs only when invoked
 * directly. {@code @TaskAction} reaches out to the network, so the
 * task is intentionally NOT configuration-cache friendly (a CC cache
 * hit would skip the fetch entirely, defeating the purpose). Invoke
 * with {@code --no-configuration-cache} if your project enables CC by
 * default in {@code gradle.properties}.
 */
public abstract class ResolveVersionsTask extends DefaultTask {

    /**
     * The Minecraft version to resolve versions for. Defaults to the
     * project's {@code minecraft_version} property (wired by the
     * configurator); the {@code --mc} CLI option overrides at task-run
     * time so a maintainer can target a future MC version.
     */
    @Input
    @Option(option = "mc", description =
            "Minecraft version to resolve versions for. Defaults to the project's minecraft_version property.")
    public abstract Property<String> getMinecraftVersion();

    /**
     * Allay cache root ({@code {gradleUserHome}/caches/allay}). The
     * versions/ subdirectory is computed from this. {@code Internal}
     * because the per-user cache path varies across machines — making
     * it an input would create spurious CC misses.
     */
    @Internal
    public abstract DirectoryProperty getAllayCacheRoot();

    @TaskAction
    public void run() {
        String mc = getMinecraftVersion().getOrNull();
        if (mc == null || mc.isBlank()) {
            throw new GradleException(
                    "Allay: :allayResolveVersions requires a Minecraft version."
                            + " Set minecraft_version in gradle.properties or pass --mc <version>.");
        }

        Path cacheRoot = getAllayCacheRoot().getAsFile().get().toPath();
        Path target = VersionDefaultsCache.resolve(cacheRoot, mc);

        getLogger().lifecycle("Allay: resolving latest versions for MC {} ...", mc);

        VersionFetcher fetcher = new VersionFetcher();
        VersionDefaults.VersionPairing pairing = fetcher.fetchAll(mc, getLogger());

        VersionDefaultsCache.write(target, mc, pairing, Instant.now());

        getLogger().lifecycle("Allay: cache written to {}", target);
        logSummary(pairing);
        getLogger().lifecycle("");
        getLogger().lifecycle("After a minecraft_version change, also run:");
        getLogger().lifecycle("  ./gradlew prepareDevWorld    — re-initialize dev world for the new MC version");
        getLogger().lifecycle("  ./gradlew clean build        — game JARs + libraries re-fetch automatically");
    }

    private void logSummary(VersionDefaults.VersionPairing pairing) {
        VersionDefaults.LoaderVersions loaders = pairing.loaders();
        getLogger().lifecycle("  loader_version (fabric):   {}", display(loaders.fabric()));
        getLogger().lifecycle("  loader_version (neoforge): {}", display(loaders.neoforge()));
        getLogger().lifecycle("  loader_version (forge):    {}", display(loaders.forge()));
        getLogger().lifecycle("  fabric_version:            {}", display(pairing.fabricApi()));
        getLogger().lifecycle("  mod_menu_version:          {}", display(pairing.modMenu()));
    }

    private static String display(String value) {
        return value == null ? "(unresolved — see warnings above; static-table fallback applies)" : value;
    }
}
