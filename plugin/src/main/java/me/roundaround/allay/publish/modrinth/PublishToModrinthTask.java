package me.roundaround.allay.publish.modrinth;

import com.google.gson.Gson;
import me.roundaround.allay.AllayTaskGroups;

import me.roundaround.allay.game.MojangManifest;
import me.roundaround.allay.publish.ChangelogRenderer;
import me.roundaround.allay.publish.GameVersionResolver;
import me.roundaround.allay.publish.PublishPreview;
import me.roundaround.allay.publish.PublishedVersionsCache;
import me.roundaround.allay.publish.ReleaseMetadata;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Workflow 1 (initial upload) for Modrinth. Uploads the
 * primary JAR + optional sources JAR with version metadata pulled from
 * the {@code release} DSL block, then caches the returned version ID at
 * {@code {projectCache}/release/published-versions.json} so the workflow
 * 2 + 3 tasks can reference the published artifact.
 *
 * <p>Naming: the version title ({@code name}) is
 * {@code "{modVersion} for {mcRange} {Loader}"} (e.g.
 * {@code "2.0.0 for 26.1-26.1.2 Fabric"}); the unique
 * {@code version_number} slug is {@code "{modVersion}+{minecraftVersion}-{loaderId}"}
 * (e.g. {@code "2.0.0+26.1-fabric"}), which stays loader-distinct so all
 * loaders coexist in one project.
 *
 * <p>Skip rules: {@code projectId} unset → silent skip;
 * {@code projectId} set but {@code modrinth_token} unset → fail with a
 * clear "missing credential" message.
 *
 * <p>Caching is disabled — the task talks to a remote server every time
 * (dedup via the cache file is intentional, but Gradle's
 * up-to-date check would skip re-uploads after a metadata-only change).
 */
@DisableCachingByDefault(because = "Network upload — must run every invocation")
public abstract class PublishToModrinthTask extends DefaultTask {

    public PublishToModrinthTask() {
        setGroup(AllayTaskGroups.PUBLISHING);
        setDescription("Uploads the current build's JAR(s) to Modrinth as a new version (workflow 1).");
    }

    /** Modrinth project slug or Base62 ID. {@link Optional} — task skips when unset. */
    @Input
    @Optional
    public abstract Property<String> getProjectId();

    /**
     * Modrinth PAT. Marked {@link Internal} — never include in cache keys
     * even if Gradle's up-to-date checking gets re-enabled later.
     */
    @Internal
    public abstract Property<String> getToken();

    /** Modrinth API base URL — overridable for tests. */
    @Input
    public abstract Property<String> getBaseUrl();

    /** Friendly mod display name (from {@code allay.displayName}, else {@code mod_id}). */
    @Input
    public abstract Property<String> getModName();

    /** Bare mod version ({@code mod_version}, e.g. {@code 2.0.0}) — the leading token of both name + slug. */
    @Input
    public abstract Property<String> getModVersion();

    /** Build's {@code minecraft_version} — the primary MC baked into the {@code version_number} slug. */
    @Input
    public abstract Property<String> getMinecraftVersion();

    /** Loader id ({@code fabric}/{@code neoforge}/{@code forge}) — the {@code version_number} slug suffix. */
    @Input
    public abstract Property<String> getLoaderId();

    /** Loader display name ({@code Fabric}/{@code NeoForge}/{@code Forge}) — the trailing token of the title. */
    @Input
    public abstract Property<String> getLoaderDisplayName();

    /**
     * Modrinth {@code loaders[]} compatibility list. From {@code release.loaders},
     * default the active loader. Independent of the name/slug — a Fabric build
     * may list both {@code fabric} and {@code quilt}.
     */
    @Input
    public abstract ListProperty<String> getLoaders();

    /** Explicit {@code release.gameVersions} list; empty when a range (or nothing) was declared instead. */
    @Input
    public abstract ListProperty<String> getGameVersionsExplicit();

    /** Inclusive low MC id of a declared {@code minecraftVersions} range. */
    @Input
    @Optional
    public abstract Property<String> getRangeStart();

    /** Inclusive high MC id of a declared {@code minecraftVersions} range. */
    @Input
    @Optional
    public abstract Property<String> getRangeEnd();

    /** Mojang version manifest — enumerates the in-range point releases. */
    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getVersionManifest();

    /** {@code release}, {@code beta}, or {@code alpha}. */
    @Input
    public abstract Property<String> getVersionType();

    /** Inline {@code release.changelog} entries — rendered to bullets at task time. Highest precedence. */
    @Input
    @Optional
    public abstract ListProperty<String> getChangelogEntries();

    /**
     * Resolved changelog file (explicit {@code changelogFile} or the
     * version-matched {@code changelogDir} file). Tracked + read at task time
     * so content edits to the same version always take effect.
     */
    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getChangelogFile();

    /** Primary JAR — the shaded JAR if bundling, otherwise the standard {@code jar} output. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getPrimaryJar();

    /** Optional sources JAR (gated by {@code release.sourcesJar}). */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getSourcesJar();

    /** Per-bucket dependency map: {@code "required"} → list of project IDs/slugs, etc. */
    @Input
    public abstract MapProperty<String, List<String>> getDependencies();

    /** {@code {projectCache}/release/} directory — used to read/write the published-versions.json file. */
    @Internal
    public abstract DirectoryProperty getCacheDirectory();

    private boolean preview = false;

    @Option(option = "preview",
            description = "Dry run: print the resolved version metadata instead of uploading (no network, no credentials needed).")
    public void setPreview(boolean preview) {
        this.preview = preview;
    }

    @TaskAction
    public void publish() throws IOException, InterruptedException {
        if (preview) {
            getLogger().lifecycle(renderPreview(buildMetadata()));
            return;
        }

        if (!getProjectId().isPresent() || getProjectId().get().isBlank()) {
            getLogger().lifecycle("Modrinth: projectId not set — skipping publish.");
            return;
        }
        String projectId = getProjectId().get();

        if (!getToken().isPresent() || getToken().get().isBlank()) {
            throw new GradleException(
                    "Modrinth projectId is set ('" + projectId + "') but modrinth_token is missing. "
                            + "Add modrinth_token to gradle.properties or skip by clearing the projectId.");
        }

        ReleaseMetadata metadata = buildMetadata();
        List<ModrinthDependency> dependencies = buildDependencies();

        ModrinthClient client = new ModrinthClient(getBaseUrl().get(), getToken().get());
        String versionId = client.createVersion(projectId, metadata, dependencies);
        getLogger().lifecycle("Modrinth: published {} as version id {}",
                metadata.versionNumber(), versionId);

        // Cache the returned ID for workflow 2 + 3 lookups.
        Path projectCache = getCacheDirectory().get().getAsFile().toPath().getParent();
        // Derived from cacheDirectory's parent because the cache file lives under
        // {projectCache}/release/published-versions.json — passing the {projectCache}
        // root is what the cache class expects.
        PublishedVersionsCache cache = PublishedVersionsCache.open(projectCache);
        cache.put("modrinth", metadata.versionNumber(), versionId);
        cache.save();
    }

    // Package-private for direct unit coverage of the title/slug/game-version composition.
    ReleaseMetadata buildMetadata() throws IOException {
        List<ReleaseMetadata.Attachment> attachments = new ArrayList<>();
        attachments.add(new ReleaseMetadata.Attachment(
                getPrimaryJar().get().getAsFile().toPath(), "primary"));
        for (java.io.File sourcesFile : getSourcesJar()) {
            attachments.add(new ReleaseMetadata.Attachment(
                    sourcesFile.toPath(), "sources"));
        }

        String modVersion = getModVersion().get();
        String loaderId = getLoaderId().get();
        GameVersionResolver.Resolved resolved = GameVersionResolver.resolve(
                getGameVersionsExplicit().getOrElse(List.of()),
                getRangeStart().getOrNull(), getRangeEnd().getOrNull(),
                getMinecraftVersion().get(), readManifest());

        String name = modVersion + " for " + resolved.displayRange() + " " + getLoaderDisplayName().get();
        String versionNumber = modVersion + "+" + getMinecraftVersion().get() + "-" + loaderId;
        List<String> loaders = getLoaders().getOrElse(List.of());
        if (loaders.isEmpty()) {
            loaders = List.of(loaderId);
        }

        String changelog = ChangelogRenderer.render(
                getChangelogEntries().getOrElse(List.of()),
                getChangelogFile().isPresent() ? getChangelogFile().get().getAsFile() : null);

        return new ReleaseMetadata(
                name,
                versionNumber,
                resolved.gameVersions(),
                loaders,
                getVersionType().get(),
                changelog,
                attachments);
    }

    // Package-private for direct unit coverage of the --preview output.
    String renderPreview(ReleaseMetadata metadata) {
        List<PublishPreview.Row> rows = List.of(
                new PublishPreview.Row("Project ID",
                        getProjectId().isPresent() && !getProjectId().get().isBlank()
                                ? getProjectId().get() : "(unset — publish would be skipped)"),
                new PublishPreview.Row("API", getBaseUrl().get()),
                new PublishPreview.Row("Title", metadata.displayName()),
                new PublishPreview.Row("Version number", metadata.versionNumber()),
                new PublishPreview.Row("Type", metadata.versionType()),
                new PublishPreview.Row("Game versions", String.join(", ", metadata.gameVersions())),
                new PublishPreview.Row("Loaders", String.join(", ", metadata.loaders())),
                new PublishPreview.Row("Files", PublishPreview.files(metadata)),
                new PublishPreview.Row("Dependencies", PublishPreview.deps(getDependencies().getOrElse(Map.of()))),
                new PublishPreview.Row("Changelog", PublishPreview.orNone(metadata.changelog())));
        return PublishPreview.render("Modrinth · dry run (no upload)", rows);
    }

    private MojangManifest readManifest() throws IOException {
        if (!getVersionManifest().isPresent()) {
            return null;
        }
        Path file = getVersionManifest().get().getAsFile().toPath();
        if (!Files.isRegularFile(file)) {
            return null;
        }
        return new Gson().fromJson(Files.readString(file), MojangManifest.class);
    }

    private List<ModrinthDependency> buildDependencies() {
        Map<String, List<String>> bucketed = getDependencies().getOrElse(Map.of());
        List<ModrinthDependency> result = new ArrayList<>();
        addBucket(result, bucketed, "required");
        addBucket(result, bucketed, "optional");
        addBucket(result, bucketed, "incompatible");
        addBucket(result, bucketed, "embedded");
        return result;
    }

    private static void addBucket(
            List<ModrinthDependency> out, Map<String, List<String>> bucketed, String bucket) {
        for (String id : bucketed.getOrDefault(bucket, List.of())) {
            out.add(new ModrinthDependency(id, bucket));
        }
    }
}
