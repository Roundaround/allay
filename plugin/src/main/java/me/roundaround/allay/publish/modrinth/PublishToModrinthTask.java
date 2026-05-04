package me.roundaround.allay.publish.modrinth;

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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Workflow 1 (initial upload) for Modrinth (SPEC §5.14). Uploads the
 * primary JAR + per-variant JARs + optional sources JAR with version
 * metadata pulled from the {@code release} DSL block, then caches the
 * returned version ID at {@code {projectCache}/release/published-versions.json}
 * so the workflow 2 + 3 tasks can reference the published artifact.
 *
 * <p>Skip rules per SPEC: {@code projectId} unset → silent skip;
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
        setGroup("Allay");
        setDescription("Uploads the current build's JAR(s) to Modrinth as a new version (SPEC §5.14, workflow 1).");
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

    /** Mod display name (from {@code mod_id} unless overridden). */
    @Input
    public abstract Property<String> getModName();

    /** Full version string ({@code modVersion+minecraftVersion}). */
    @Input
    public abstract Property<String> getFullVersion();

    /** Game-version slugs to attach to the upload. */
    @Input
    public abstract ListProperty<String> getGameVersions();

    /** Loader slugs to attach. */
    @Input
    public abstract ListProperty<String> getLoaders();

    /** {@code release}, {@code beta}, or {@code alpha}. */
    @Input
    public abstract Property<String> getVersionType();

    /** Markdown changelog. May be empty. */
    @Input
    @Optional
    public abstract Property<String> getChangelog();

    /** Primary JAR — the shaded JAR if bundling, otherwise the standard {@code jar} output. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getPrimaryJar();

    /** Per-variant attachments (binary JARs) — in declaration order. */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getVariantJars();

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

    @TaskAction
    public void publish() throws IOException, InterruptedException {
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
                getGameVersions().get(),
                getLoaders().get(),
                getVersionType().get(),
                getChangelog().getOrElse(""),
                attachments);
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

    /**
     * Heuristic: pull the variant suffix out of a filename like
     * {@code testmod-0.1.0+26.1-ALPHA.jar} → {@code "ALPHA"}. The label is
     * only used for log output; getting it wrong doesn't break the upload.
     */
    private static String deriveVariantLabel(String filename) {
        String stripped = filename.endsWith(".jar")
                ? filename.substring(0, filename.length() - 4)
                : filename;
        int lastDash = stripped.lastIndexOf('-');
        return lastDash < 0 ? stripped : "variant=" + stripped.substring(lastDash + 1);
    }
}
