package me.roundaround.allay.publish.curseforge;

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
import org.gradle.api.tasks.options.Option;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Workflow 1 (initial upload) for CurseForge. Same shape as
 * {@link me.roundaround.allay.publish.modrinth.PublishToModrinthTask}
 * but with the per-platform translations CurseForge requires:
 *
 * <ul>
 *   <li><strong>Numeric project ID</strong> instead of slug.</li>
 *   <li><strong>Game-version slugs → numeric IDs</strong> via a
 *       {@code GET /api/game/versions} call. The slug list combines the
 *       resolved MC versions, the loader name ({@code Fabric},
 *       {@code NeoForge}, {@code Forge}), and the environment(s)
 *       ({@code Client} / {@code Server}) — CurseForge requires at least one
 *       of the last group. Unknown slugs are warned and dropped.</li>
 *   <li><strong>{@code parentFileID}</strong> for additional files
 *       (sources) — the client handles the upload sequencing.</li>
 *   <li><strong>Slug-based dependency relations</strong> (CF's one
 *       slug-accepting field).</li>
 * </ul>
 *
 * <p>The file's {@code displayName} matches the Modrinth title —
 * {@code "{modVersion} for {mcRange} {Loader}"}.
 *
 * <p>Same skip rules as the Modrinth task: missing projectId → silent
 * skip; projectId-set + missing token → fail loud.
 */
@DisableCachingByDefault(because = "Network upload — must run every invocation")
public abstract class PublishToCurseForgeTask extends DefaultTask {

    public PublishToCurseForgeTask() {
        setGroup(AllayTaskGroups.PUBLISHING);
        setDescription("Uploads the current build's JAR(s) to CurseForge as a new file (workflow 1).");
    }

    @Input
    @Optional
    public abstract Property<Integer> getProjectId();

    @Internal
    public abstract Property<String> getToken();

    @Input
    public abstract Property<String> getBaseUrl();

    /** Friendly mod display name (from {@code allay.displayName}, else {@code mod_id}). */
    @Input
    public abstract Property<String> getModName();

    /** Bare mod version ({@code mod_version}) — the leading token of the file displayName + cache slug. */
    @Input
    public abstract Property<String> getModVersion();

    /** Build's {@code minecraft_version} — the primary MC baked into the cache slug. */
    @Input
    public abstract Property<String> getMinecraftVersion();

    /** Loader id ({@code fabric}/{@code neoforge}/{@code forge}) — the cache slug suffix. */
    @Input
    public abstract Property<String> getLoaderId();

    /** Loader display name ({@code Fabric}/{@code NeoForge}/{@code Forge}) — the title's trailing token. */
    @Input
    public abstract Property<String> getLoaderDisplayName();

    /**
     * CF modloader slugs to mark this file compatible with ({@code Fabric},
     * {@code Quilt}, …). From {@code release.loaders}, default the active
     * loader. Independent of the name — a Fabric build may list both
     * {@code Fabric} and {@code Quilt}.
     */
    @Input
    public abstract ListProperty<String> getLoaderSlugs();

    /**
     * CF environment slugs ({@code Client} / {@code Server}) to tag the file
     * with. CurseForge rejects an upload carrying no entry from its
     * "Environment" version group ({@code errorCode 1021}), so an empty list
     * falls back to both sides.
     */
    @Input
    public abstract ListProperty<String> getEnvironmentSlugs();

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

    @Input
    public abstract Property<String> getVersionType();

    /** Inline {@code release.changelog} entries — rendered to bullets at task time. Highest precedence. */
    @Input
    @Optional
    public abstract ListProperty<String> getChangelogEntries();

    /** Resolved changelog file (explicit or version-matched). Tracked + read at task time. */
    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getChangelogFile();

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getPrimaryJar();

    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getSourcesJar();

    /** Per-bucket dependency map keyed by slug (NOT numeric ID). */
    @Input
    public abstract MapProperty<String, List<String>> getDependencies();

    @Internal
    public abstract DirectoryProperty getCacheDirectory();

    private boolean preview = false;

    @Option(option = "preview",
            description = "Dry run: print the resolved file metadata instead of uploading (no network, no credentials needed).")
    public void setPreview(boolean preview) {
        this.preview = preview;
    }

    @TaskAction
    public void publish() throws IOException, InterruptedException {
        if (preview) {
            GameVersionResolver.Resolved resolved = GameVersionResolver.resolve(
                    getGameVersionsExplicit().getOrElse(List.of()),
                    getRangeStart().getOrNull(), getRangeEnd().getOrNull(),
                    getMinecraftVersion().get(), readManifest());
            getLogger().lifecycle(renderPreview(buildMetadata(resolved), resolved,
                    effectiveLoaderSlugs(), effectiveEnvironmentSlugs()));
            return;
        }

        if (!getProjectId().isPresent()) {
            getLogger().lifecycle("CurseForge: projectId not set — skipping publish.");
            return;
        }
        int projectId = getProjectId().get();

        if (!getToken().isPresent() || getToken().get().isBlank()) {
            throw new GradleException(
                    "CurseForge projectId is set (" + projectId + ") but curseforge_token is missing. "
                            + "Add curseforge_token to gradle.properties or skip by clearing the projectId.");
        }

        GameVersionResolver.Resolved resolved = GameVersionResolver.resolve(
                getGameVersionsExplicit().getOrElse(List.of()),
                getRangeStart().getOrNull(), getRangeEnd().getOrNull(),
                getMinecraftVersion().get(), readManifest());

        // CF's gameVersions list mixes MC versions + loader(s) + environment(s) in one numeric array.
        List<String> slugs = new ArrayList<>(resolved.gameVersions());
        slugs.addAll(effectiveLoaderSlugs());
        slugs.addAll(effectiveEnvironmentSlugs());

        CurseForgeClient client = new CurseForgeClient(getBaseUrl().get(), getToken().get());

        // Slug → ID lookup. Failure here is non-fatal (e.g. CF API down) — log and bail
        // rather than crashing the build, since the consumer can re-run the task.
        Map<String, Integer> resolvedIds = client.lookupGameVersionIds(slugs);
        Set<String> missing = new LinkedHashSet<>(slugs);
        missing.removeAll(resolvedIds.keySet());
        if (!missing.isEmpty()) {
            getLogger().warn(
                    "CurseForge: dropped unrecognized game-version slugs: {}. "
                            + "Check spelling against CurseForge's slug list at {}/api/game/versions.",
                    missing, getBaseUrl().get());
        }
        List<Integer> gameVersionIds = new ArrayList<>(resolvedIds.values());

        ReleaseMetadata metadata = buildMetadata(resolved);
        List<CurseForgeRelation> relations = buildRelations();

        String fileId = client.uploadVersion(projectId, metadata, gameVersionIds, relations);
        getLogger().lifecycle("CurseForge: published {} as file id {}",
                metadata.versionNumber(), fileId);

        Path projectCache = getCacheDirectory().get().getAsFile().toPath().getParent();
        PublishedVersionsCache cache = PublishedVersionsCache.open(projectCache);
        cache.put("curseforge", metadata.versionNumber(), fileId);
        cache.save();
    }

    private ReleaseMetadata buildMetadata(GameVersionResolver.Resolved resolved) {
        List<ReleaseMetadata.Attachment> attachments = new ArrayList<>();
        attachments.add(new ReleaseMetadata.Attachment(
                getPrimaryJar().get().getAsFile().toPath(), "primary"));
        for (java.io.File sourcesFile : getSourcesJar()) {
            attachments.add(new ReleaseMetadata.Attachment(
                    sourcesFile.toPath(), "sources"));
        }

        String modVersion = getModVersion().get();
        String displayName = modVersion + " for " + resolved.displayRange() + " " + getLoaderDisplayName().get();
        // version_number isn't a CF field, but the cache + log key on it; keep it
        // loader-distinct like the Modrinth slug so the published-versions cache
        // doesn't collide across loaders.
        String versionNumber = modVersion + "+" + getMinecraftVersion().get() + "-" + getLoaderId().get();

        String changelog = ChangelogRenderer.render(
                getChangelogEntries().getOrElse(List.of()),
                getChangelogFile().isPresent() ? getChangelogFile().get().getAsFile() : null);

        return new ReleaseMetadata(
                displayName,
                versionNumber,
                // gameVersions in metadata is unused on the CF path (the numeric IDs go
                // straight into uploadVersion(...)), but keep the field populated for
                // log output + symmetry with the Modrinth path.
                resolved.gameVersions(),
                List.of(),  // CF doesn't use loaders[] — they're folded into gameVersions.
                getVersionType().get(),
                changelog,
                attachments);
    }

    /** Loader slugs, falling back to the active loader when none are configured. */
    private List<String> effectiveLoaderSlugs() {
        List<String> loaderSlugs = getLoaderSlugs().getOrElse(List.of());
        return loaderSlugs.isEmpty() ? List.of(getLoaderDisplayName().get()) : loaderSlugs;
    }

    /** Environment slugs, falling back to both sides — CF refuses an upload with none. */
    private List<String> effectiveEnvironmentSlugs() {
        List<String> environments = getEnvironmentSlugs().getOrElse(List.of());
        return environments.isEmpty() ? CurseForgeEnvironments.BOTH : environments;
    }

    // Package-private for direct unit coverage of the --preview output.
    String renderPreview(ReleaseMetadata metadata, GameVersionResolver.Resolved resolved,
            List<String> loaderSlugs, List<String> environmentSlugs) {
        List<PublishPreview.Row> rows = List.of(
                new PublishPreview.Row("Project ID",
                        getProjectId().isPresent() ? String.valueOf(getProjectId().get())
                                : "(unset — publish would be skipped)"),
                new PublishPreview.Row("API", getBaseUrl().get()),
                new PublishPreview.Row("File name", metadata.displayName()),
                new PublishPreview.Row("Type", metadata.versionType()),
                new PublishPreview.Row("Game versions", String.join(", ", resolved.gameVersions())),
                new PublishPreview.Row("Loaders", String.join(", ", loaderSlugs)),
                new PublishPreview.Row("Environments", String.join(", ", environmentSlugs)),
                new PublishPreview.Row("Files", PublishPreview.files(metadata)),
                new PublishPreview.Row("Dependencies", PublishPreview.deps(getDependencies().getOrElse(Map.of()))),
                new PublishPreview.Row("Changelog", PublishPreview.orNone(metadata.changelog())));
        return PublishPreview.render("CurseForge · dry run (no upload)", rows);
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

    private List<CurseForgeRelation> buildRelations() {
        Map<String, List<String>> bucketed = getDependencies().getOrElse(Map.of());
        List<CurseForgeRelation> result = new ArrayList<>();
        addRelationBucket(result, bucketed, "required", "requiredDependency");
        addRelationBucket(result, bucketed, "optional", "optionalDependency");
        addRelationBucket(result, bucketed, "incompatible", "incompatible");
        addRelationBucket(result, bucketed, "embedded", "embeddedLibrary");
        return result;
    }

    private static void addRelationBucket(
            List<CurseForgeRelation> out,
            Map<String, List<String>> bucketed,
            String bucket,
            String cfRelationType) {
        for (String slug : bucketed.getOrDefault(bucket, List.of())) {
            out.add(new CurseForgeRelation(slug, cfRelationType));
        }
    }
}
