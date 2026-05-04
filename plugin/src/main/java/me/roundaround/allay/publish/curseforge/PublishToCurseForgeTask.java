package me.roundaround.allay.publish.curseforge;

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
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Workflow 1 (initial upload) for CurseForge (SPEC §5.14). Same shape as
 * {@link me.roundaround.allay.publish.modrinth.PublishToModrinthTask}
 * but with the per-platform translations CurseForge requires:
 *
 * <ul>
 *   <li><strong>Numeric project ID</strong> instead of slug.</li>
 *   <li><strong>Game-version slugs → numeric IDs</strong> via a
 *       {@code GET /api/game/versions} call. The slug list combines MC
 *       versions, loader names ({@code Fabric}, {@code NeoForge},
 *       {@code Forge}), and Java version ({@code Java 21}). Unknown
 *       slugs are warned and dropped — wrong slugs would still produce
 *       a valid upload, just with fewer attached versions.</li>
 *   <li><strong>{@code parentFileID}</strong> for additional files
 *       (variant JARs, sources) — the client handles the upload
 *       sequencing.</li>
 *   <li><strong>Slug-based dependency relations</strong> (CF's one
 *       slug-accepting field). The DSL takes Integer project IDs, but
 *       the relations API needs slugs; the configurator passes
 *       slug-formatted strings via the dependencies map.</li>
 * </ul>
 *
 * <p>Same skip rules as the Modrinth task: missing projectId → silent
 * skip; projectId-set + missing token → fail loud.
 */
@DisableCachingByDefault(because = "Network upload — must run every invocation")
public abstract class PublishToCurseForgeTask extends DefaultTask {

    public PublishToCurseForgeTask() {
        setGroup("Allay");
        setDescription("Uploads the current build's JAR(s) to CurseForge as a new file (SPEC §5.14, workflow 1).");
    }

    @Input
    @Optional
    public abstract Property<Integer> getProjectId();

    @Internal
    public abstract Property<String> getToken();

    @Input
    public abstract Property<String> getBaseUrl();

    @Input
    public abstract Property<String> getModName();

    @Input
    public abstract Property<String> getFullVersion();

    /** Game-version slugs (MC + loader + Java version). Resolved to CF numeric IDs at task time. */
    @Input
    public abstract ListProperty<String> getGameVersionSlugs();

    @Input
    public abstract Property<String> getVersionType();

    @Input
    @Optional
    public abstract Property<String> getChangelog();

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getPrimaryJar();

    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getVariantJars();

    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getSourcesJar();

    /** Per-bucket dependency map keyed by slug (NOT numeric ID). */
    @Input
    public abstract MapProperty<String, List<String>> getDependencies();

    @Internal
    public abstract DirectoryProperty getCacheDirectory();

    @TaskAction
    public void publish() throws IOException, InterruptedException {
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

        CurseForgeClient client = new CurseForgeClient(getBaseUrl().get(), getToken().get());

        // Slug → ID lookup. Failure here is non-fatal (e.g. CF API down) — log and bail
        // rather than crashing the build, since the consumer can re-run the task.
        List<String> slugs = getGameVersionSlugs().get();
        Map<String, Integer> resolved = client.lookupGameVersionIds(slugs);
        Set<String> missing = new LinkedHashSet<>(slugs);
        missing.removeAll(resolved.keySet());
        if (!missing.isEmpty()) {
            getLogger().warn(
                    "CurseForge: dropped unrecognized game-version slugs: {}. "
                            + "Check spelling against CurseForge's slug list at {}/api/game/versions.",
                    missing, getBaseUrl().get());
        }
        List<Integer> gameVersionIds = new ArrayList<>(resolved.values());

        ReleaseMetadata metadata = buildMetadata();
        List<CurseForgeRelation> relations = buildRelations();

        String fileId = client.uploadVersion(projectId, metadata, gameVersionIds, relations);
        getLogger().lifecycle("CurseForge: published {} as file id {}",
                metadata.versionNumber(), fileId);

        Path projectCache = getCacheDirectory().get().getAsFile().toPath().getParent();
        PublishedVersionsCache cache = PublishedVersionsCache.open(projectCache);
        cache.put("curseforge", metadata.versionNumber(), fileId);
        cache.save();
    }

    private ReleaseMetadata buildMetadata() {
        List<ReleaseMetadata.Attachment> attachments = new ArrayList<>();
        attachments.add(new ReleaseMetadata.Attachment(
                getPrimaryJar().get().getAsFile().toPath(), "primary"));
        for (java.io.File variantJar : getVariantJars()) {
            attachments.add(new ReleaseMetadata.Attachment(
                    variantJar.toPath(),
                    deriveVariantLabel(variantJar.getName())));
        }
        for (java.io.File sourcesFile : getSourcesJar()) {
            attachments.add(new ReleaseMetadata.Attachment(
                    sourcesFile.toPath(), "sources"));
        }
        return new ReleaseMetadata(
                getModName().get() + " " + getFullVersion().get(),
                getFullVersion().get(),
                // gameVersions in metadata is unused on the CF path (the numeric IDs go
                // straight into uploadVersion(...)), but keep the field populated for
                // log output + symmetry with the Modrinth path.
                getGameVersionSlugs().get(),
                List.of(),  // CF doesn't use loaders[] — they're folded into gameVersions.
                getVersionType().get(),
                getChangelog().getOrElse(""),
                attachments);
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

    private static String deriveVariantLabel(String filename) {
        String stripped = filename.endsWith(".jar")
                ? filename.substring(0, filename.length() - 4)
                : filename;
        int lastDash = stripped.lastIndexOf('-');
        return lastDash < 0 ? stripped : "variant=" + stripped.substring(lastDash + 1);
    }
}
