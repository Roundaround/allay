package me.roundaround.allay.publish;

import me.roundaround.allay.AllayTaskGroups;

import me.roundaround.allay.publish.curseforge.CurseForgeClient;
import me.roundaround.allay.publish.curseforge.CurseForgeLoaders;
import me.roundaround.allay.publish.modrinth.ModrinthClient;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Workflow 2 (compatibility update). Patches an already-published
 * version's game-version and loader compatibility lists. Shared base for the per-host
 * tasks ({@code updateModrinthCompatibility}, {@code updateCurseForgeCompatibility})
 * and the {@code updateCompatibility} umbrella — they differ only in which
 * platform(s) {@link #modrinthInScope()} / {@link #curseforgeInScope()} return.
 *
 * <p>CLI options (Gradle's {@code @Option} surface):
 *
 * <ul>
 *   <li>{@code --add-version=X} (repeatable) — merge into the existing list.</li>
 *   <li>{@code --remove-version=X} (repeatable) — drop from the existing list
 *       (Modrinth only; see the CurseForge note below).</li>
 *   <li>{@code --replace} — replace the existing game-version list entirely
 *       with the supplied {@code --add-version} args.</li>
 *   <li>{@code --add-loader=X} / {@code --remove-loader=X} (repeatable) —
 *       loader ids ({@code fabric}, {@code quilt}, …) merged into the
 *       version's loader list the same way (never affected by
 *       {@code --replace}).</li>
 *   <li>{@code --target-version=X} — published version to update; defaults
 *       to the current build's full version. (Not {@code --version}: Gradle
 *       claims that one globally and prints its own version instead.)</li>
 *   <li>{@code --preview} — dry run: print the resolved change per in-scope
 *       platform and call no API (no network, no credentials needed).</li>
 * </ul>
 *
 * <p>Per-platform behavior diverges because the two upload APIs do:
 *
 * <ul>
 *   <li><strong>Modrinth</strong> exposes a version GET, so the task reads the
 *       existing {@code game_versions} + {@code loaders}, applies
 *       add/remove/replace, and {@code PATCH}es the merged sets. Strict —
 *       failures throw.</li>
 *   <li><strong>CurseForge</strong>'s upload API has NO read endpoint, so a
 *       true merge is impossible. The task can only <em>set</em> the full
 *       mixed array (MC versions + loaders + environments), so it treats the
 *       {@code --add-version} args as the complete MC list and always
 *       replaces; the loader entries are the build's configured
 *       {@code release.loaders} ∪ {@code --add-loader} ∖ {@code --remove-loader}.
 *       {@code --remove-version} is unsupported (warned), and an empty MC set
 *       is refused rather than silently clearing all game versions.
 *       Best-effort — failures warn, they don't fail the build.</li>
 * </ul>
 */
@DisableCachingByDefault(because = "Network call — must run every invocation")
public abstract class AbstractUpdateCompatibilityTask extends DefaultTask {

    protected AbstractUpdateCompatibilityTask() {
        setGroup(AllayTaskGroups.PUBLISHING);
    }

    // ---- CLI options ----

    private final List<String> addVersions = new ArrayList<>();
    private final List<String> removeVersions = new ArrayList<>();
    private final List<String> addLoaders = new ArrayList<>();
    private final List<String> removeLoaders = new ArrayList<>();
    private boolean replace = false;
    private String versionOverride;
    private boolean preview = false;

    @Option(option = "add-version", description = "Add a game version. Repeatable.")
    public void setAddVersion(List<String> versions) {
        // Gradle's CLI parser collects repeated --add-version=X args here.
        this.addVersions.addAll(versions);
    }

    @Option(option = "remove-version", description = "Remove a game version (Modrinth only). Repeatable.")
    public void setRemoveVersion(List<String> versions) {
        this.removeVersions.addAll(versions);
    }

    @Option(option = "add-loader", description = "Add a loader (fabric, quilt, neoforge, forge). Repeatable.")
    public void setAddLoader(List<String> loaders) {
        this.addLoaders.addAll(loaders);
    }

    @Option(option = "remove-loader", description = "Remove a loader. Repeatable.")
    public void setRemoveLoader(List<String> loaders) {
        this.removeLoaders.addAll(loaders);
    }

    @Option(option = "replace", description = "Replace the existing game-version list entirely with --add-version args.")
    public void setReplace(boolean replace) {
        this.replace = replace;
    }

    @Option(option = "target-version", description = "Published version to update. Defaults to the current build's version.")
    public void setVersionOverride(String version) {
        this.versionOverride = version;
    }

    @Option(option = "preview",
            description = "Dry run: print the resolved compatibility change per platform instead of calling the API "
                    + "(no network, no credentials needed).")
    public void setPreview(boolean preview) {
        this.preview = preview;
    }

    // ---- Wired inputs ----

    @Input
    @Optional
    public abstract Property<String> getModrinthProjectId();

    @Internal
    public abstract Property<String> getModrinthToken();

    @Input
    public abstract Property<String> getModrinthBaseUrl();

    @Input
    @Optional
    public abstract Property<Integer> getCurseforgeProjectId();

    @Internal
    public abstract Property<String> getCurseforgeToken();

    @Input
    public abstract Property<String> getCurseforgeBaseUrl();

    /** The current build's full version — fallback when {@code --target-version} isn't passed. */
    @Input
    public abstract Property<String> getDefaultFullVersion();

    /**
     * Loader/environment/Java slugs that must be preserved in CurseForge's
     * gameVersions list (it mixes MC + loader + environment + Java versions in
     * one numeric array, and a workflow-2 update has to keep the non-MC entries
     * to avoid accidentally removing them — an update with no environment entry
     * is rejected the same way an upload is).
     */
    @Input
    public abstract ListProperty<String> getCurseforgeFixedSlugs();

    @Internal
    public abstract DirectoryProperty getCacheDirectory();

    /** Whether this task targets Modrinth — fixed per subclass, {@code --platform}-driven for the umbrella. */
    protected abstract boolean modrinthInScope();

    /** Whether this task targets CurseForge. */
    protected abstract boolean curseforgeInScope();

    /** Error message when neither platform is in scope — overridden by the umbrella to name the bad {@code --platform}. */
    protected String scopeError() {
        return "No platform in scope for this compatibility update.";
    }

    @TaskAction
    public void update() throws IOException, InterruptedException {
        boolean modrinth = modrinthInScope();
        boolean curseforge = curseforgeInScope();
        if (!modrinth && !curseforge) {
            throw new GradleException(scopeError());
        }

        String version = versionOverride != null ? versionOverride : getDefaultFullVersion().get();
        Path projectCache = getCacheDirectory().get().getAsFile().toPath().getParent();
        PublishedVersionsCache cache = PublishedVersionsCache.open(projectCache);

        if (preview) {
            StringBuilder sb = new StringBuilder();
            if (modrinth) {
                sb.append(renderModrinthPreview(version, cache.get("modrinth", version)));
            }
            if (curseforge) {
                sb.append(renderCurseforgePreview(version, cache.get("curseforge", version)));
            }
            getLogger().lifecycle(sb.toString());
            return;
        }

        List<String> outcomes = new ArrayList<>();
        if (modrinth) {
            outcomes.add(updateModrinth(version, cache));
        }
        if (curseforge) {
            outcomes.add(updateCurseforge(version, cache));
        }

        for (String outcome : outcomes) {
            getLogger().lifecycle("  {}", outcome);
        }
    }

    private String updateModrinth(String version, PublishedVersionsCache cache)
            throws IOException, InterruptedException {
        if (!getModrinthProjectId().isPresent() || getModrinthProjectId().get().isBlank()) {
            return "Modrinth: skipped (projectId not set)";
        }
        String token = getModrinthToken().getOrElse("");
        if (token.isBlank()) {
            throw new GradleException(
                    "Modrinth projectId is set but modrinth_token is missing — cannot update.");
        }
        String projectId = getModrinthProjectId().get();
        ModrinthClient client = new ModrinthClient(getModrinthBaseUrl().get(), token);

        String versionId = cache.get("modrinth", version);
        if (versionId == null) {
            // Fallback: query the project's versions list and match by version_number.
            versionId = client.findVersionId(projectId, version);
            if (versionId == null) {
                return "Modrinth: version '" + version + "' not found (cache empty + no API match)";
            }
        }

        ModrinthClient.VersionCompatibility existing = client.getVersionCompatibility(versionId);
        List<String> merged = computeMergedGameVersions(existing.gameVersions());
        List<String> loaders = computeMergedLoaders(existing.loaders());
        if (loaders.isEmpty()) {
            return "Modrinth: refusing to clear every loader on version " + versionId
                    + " (existing " + existing.loaders() + ", --remove-loader " + removeLoaders + ")";
        }
        client.patchVersionCompatibility(versionId, merged, loaders);
        return "Modrinth: updated version " + versionId + " → " + merged + " " + loaders;
    }

    private String updateCurseforge(String version, PublishedVersionsCache cache)
            throws IOException, InterruptedException {
        if (!getCurseforgeProjectId().isPresent()) {
            return "CurseForge: skipped (projectId not set)";
        }
        String token = getCurseforgeToken().getOrElse("");
        if (token.isBlank()) {
            throw new GradleException(
                    "CurseForge projectId is set but curseforge_token is missing — cannot update.");
        }
        if (!removeVersions.isEmpty()) {
            getLogger().warn(
                    "CurseForge: --remove-version is unsupported (the upload API has no endpoint to read the "
                            + "existing list, so it cannot merge). The file's game versions are REPLACED with the "
                            + "--add-version set; the removed entries simply won't be in it.");
        }
        // CF can't merge — it sets the whole MC set. Empty would clear every game
        // version (leaving a loader-only file), so refuse instead of silently wiping.
        List<String> mcSet = curseforgeMcSet();
        if (mcSet.isEmpty()) {
            return "CurseForge: refusing to clear all game versions — pass --add-version with the full MC set "
                    + "the file should list (CurseForge has no read endpoint to merge against).";
        }
        int projectId = getCurseforgeProjectId().get();
        String fileIdStr = cache.get("curseforge", version);
        if (fileIdStr == null) {
            return "CurseForge: version '" + version
                    + "' not in cache; can't resolve file ID without re-publishing. "
                    + "Manual edit required at https://www.curseforge.com/minecraft/mc-mods/<your-slug>";
        }
        int fileId = Integer.parseInt(fileIdStr);

        List<String> allSlugs = curseforgeSlugSet();

        CurseForgeClient client = new CurseForgeClient(getCurseforgeBaseUrl().get(), token);
        Map<String, Integer> resolved = client.lookupGameVersionIds(allSlugs);
        List<Integer> ids = new ArrayList<>(resolved.values());

        getLogger().info("CurseForge: resolved {} → {}", allSlugs, resolved);
        String failure = client.tryUpdateFileGameVersions(projectId, fileId, ids);
        if (failure == null) {
            return "CurseForge: updated file " + fileId + " → " + allSlugs;
        }
        return "CurseForge: API answered " + failure + " for file " + fileId + " — the live endpoint "
                + "returns 500 even when the change applied, so check the file page before editing by hand. "
                + "Target version set: " + allSlugs;
    }

    /**
     * Merge {@code existing} with {@code addVersions} and {@code removeVersions} per the
     * task's CLI option semantics. {@code --replace} short-circuits the merge — the
     * resulting list is just the {@code --add-version} args. Modrinth path only.
     */
    List<String> computeMergedGameVersions(List<String> existing) {
        if (replace) {
            return new ArrayList<>(new LinkedHashSet<>(addVersions));
        }
        Set<String> merged = new LinkedHashSet<>(existing);
        merged.addAll(addVersions);
        merged.removeAll(removeVersions);
        return new ArrayList<>(merged);
    }

    /** Loader ids: {@code existing} ∪ {@code --add-loader} ∖ {@code --remove-loader}; {@code --replace} never applies. */
    List<String> computeMergedLoaders(List<String> existing) {
        Set<String> merged = new LinkedHashSet<>(existing);
        merged.addAll(normalizeLoaders(addLoaders));
        merged.removeAll(normalizeLoaders(removeLoaders));
        return new ArrayList<>(merged);
    }

    /** The full MC-version set a CurseForge update will set — deduped {@code --add-version} args (CF always replaces). */
    List<String> curseforgeMcSet() {
        return new ArrayList<>(new LinkedHashSet<>(addVersions));
    }

    /** CF's whole mixed array: MC set + (configured loader/environment slugs ∪ added loaders ∖ removed loaders). */
    List<String> curseforgeSlugSet() {
        Set<String> slugs = new LinkedHashSet<>(curseforgeMcSet());
        slugs.addAll(getCurseforgeFixedSlugs().getOrElse(List.of()));
        normalizeLoaders(addLoaders).forEach(id -> slugs.add(CurseForgeLoaders.slug(id)));
        normalizeLoaders(removeLoaders).forEach(id -> slugs.remove(CurseForgeLoaders.slug(id)));
        return new ArrayList<>(slugs);
    }

    private static List<String> normalizeLoaders(List<String> ids) {
        return ids.stream().map(id -> id.trim().toLowerCase(java.util.Locale.ROOT)).toList();
    }

    // Package-private for direct unit coverage of the --preview output.
    String renderModrinthPreview(String version, String cachedVersionId) {
        boolean configured = getModrinthProjectId().isPresent() && !getModrinthProjectId().get().isBlank();
        List<PublishPreview.Row> rows = new ArrayList<>();
        rows.add(new PublishPreview.Row("Project ID",
                configured ? getModrinthProjectId().get() : "(unset — would skip)"));
        rows.add(new PublishPreview.Row("API", getModrinthBaseUrl().get()));
        rows.add(new PublishPreview.Row("Version", version));
        rows.add(new PublishPreview.Row("Cached version ID",
                cachedVersionId != null ? cachedVersionId : "(not cached — resolved via API at run time)"));
        if (replace) {
            rows.add(new PublishPreview.Row("Operation",
                    "replace → " + (addVersions.isEmpty() ? "(empty!)" : join(dedup(addVersions)))));
        } else {
            rows.add(new PublishPreview.Row("Add", addVersions.isEmpty() ? "(none)" : join(dedup(addVersions))));
            rows.add(new PublishPreview.Row("Remove",
                    removeVersions.isEmpty() ? "(none)" : join(dedup(removeVersions))));
            rows.add(new PublishPreview.Row("Final set", "existing ∪ add ∖ remove (computed live at run time)"));
        }
        if (!addLoaders.isEmpty() || !removeLoaders.isEmpty()) {
            rows.add(new PublishPreview.Row("Add loaders",
                    addLoaders.isEmpty() ? "(none)" : join(dedup(normalizeLoaders(addLoaders)))));
            rows.add(new PublishPreview.Row("Remove loaders",
                    removeLoaders.isEmpty() ? "(none)" : join(dedup(normalizeLoaders(removeLoaders)))));
        }
        return PublishPreview.render("Modrinth compatibility · dry run (no API call)", rows);
    }

    // Package-private for direct unit coverage of the --preview output.
    String renderCurseforgePreview(String version, String cachedFileId) {
        List<String> mcSet = curseforgeMcSet();
        List<String> allSlugs = curseforgeSlugSet();
        List<PublishPreview.Row> rows = new ArrayList<>();
        rows.add(new PublishPreview.Row("Project ID",
                getCurseforgeProjectId().isPresent() ? String.valueOf(getCurseforgeProjectId().get())
                        : "(unset — would skip)"));
        rows.add(new PublishPreview.Row("API", getCurseforgeBaseUrl().get()));
        rows.add(new PublishPreview.Row("Version", version));
        rows.add(new PublishPreview.Row("Cached file ID",
                cachedFileId != null ? cachedFileId : "(not cached — manual edit required)"));
        rows.add(new PublishPreview.Row("Target game versions",
                mcSet.isEmpty() ? "(none — pass --add-version)" : join(allSlugs)));
        if (!removeVersions.isEmpty()) {
            rows.add(new PublishPreview.Row("Note", "--remove-version ignored on CurseForge (full replace)"));
        }
        return PublishPreview.render("CurseForge compatibility · dry run (no API call)", rows);
    }

    private static List<String> dedup(List<String> in) {
        return new ArrayList<>(new LinkedHashSet<>(in));
    }

    private static String join(List<String> in) {
        return String.join(", ", in);
    }
}
