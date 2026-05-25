package me.roundaround.allay.publish;

import me.roundaround.allay.AllayTaskGroups;

import me.roundaround.allay.publish.curseforge.CurseForgeClient;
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
 * Workflow 2 (compatibility update) for SPEC §5.14. Patches an
 * already-published version's game-version compatibility list on each
 * in-scope platform. Independent from {@code assemble} — runs against
 * prior releases, not the current build.
 *
 * <p>CLI options (Gradle's {@code @Option} surface):
 *
 * <ul>
 *   <li>{@code --add-version=X} (repeatable) — merge into the existing list.</li>
 *   <li>{@code --remove-version=X} (repeatable) — drop from the existing list.</li>
 *   <li>{@code --replace} — replace the existing list entirely with the
 *       supplied {@code --add-version} args.</li>
 *   <li>{@code --version=X} — published version to update; defaults to
 *       the current build's full version.</li>
 *   <li>{@code --platform=modrinth|curseforge|all} — restrict to one
 *       platform; defaults to {@code all}.</li>
 * </ul>
 *
 * <p>Per-platform behavior (SPEC §5.14 workflow 2):
 *
 * <ul>
 *   <li>Modrinth: {@code PATCH /v2/version/{id}} with the merged set.
 *       Strict — failures throw and fail the build.</li>
 *   <li>CurseForge: {@code POST /api/projects/{id}/update-file} with
 *       the merged numeric IDs. Best-effort — any failure logs an
 *       actionable warning with the project URL + the requested set
 *       and does NOT fail the task.</li>
 * </ul>
 *
 * <p>Partial successes are surfaced clearly: "Modrinth updated;
 * CurseForge requires manual edit at <url>".
 */
@DisableCachingByDefault(because = "Network call — must run every invocation")
public abstract class UpdateCompatibilityTask extends DefaultTask {

    public UpdateCompatibilityTask() {
        setGroup(AllayTaskGroups.PUBLISHING);
        setDescription("Updates an already-published version's game-version compatibility (SPEC §5.14, workflow 2).");
    }

    // ---- CLI options ----

    private final List<String> addVersions = new ArrayList<>();
    private final List<String> removeVersions = new ArrayList<>();
    private boolean replace = false;
    private String versionOverride;
    private String platformScope = "all";

    @Option(option = "add-version", description = "Add a game version. Repeatable.")
    public void setAddVersion(List<String> versions) {
        // Gradle's CLI parser collects repeated --add-version=X args here.
        this.addVersions.addAll(versions);
    }

    @Option(option = "remove-version", description = "Remove a game version. Repeatable.")
    public void setRemoveVersion(List<String> versions) {
        this.removeVersions.addAll(versions);
    }

    @Option(option = "replace", description = "Replace the existing list entirely with --add-version args.")
    public void setReplace(boolean replace) {
        this.replace = replace;
    }

    @Option(option = "version", description = "Published version to update. Defaults to the current build's version.")
    public void setVersionOverride(String version) {
        this.versionOverride = version;
    }

    @Option(option = "platform",
            description = "Platform scope: modrinth, curseforge, or all (default).")
    public void setPlatformScope(String scope) {
        this.platformScope = scope;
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

    /** The current build's full version — fallback when {@code --version} isn't passed. */
    @Input
    public abstract Property<String> getDefaultFullVersion();

    /**
     * Loader/Java slugs that must be preserved in CurseForge's gameVersions
     * list (it mixes MC + loader + Java versions in one numeric array, and
     * a workflow-2 update has to keep the loader + Java entries to avoid
     * accidentally removing them).
     */
    @Input
    public abstract ListProperty<String> getCurseforgeFixedSlugs();

    @Internal
    public abstract DirectoryProperty getCacheDirectory();

    @TaskAction
    public void update() throws IOException, InterruptedException {
        String version = versionOverride != null ? versionOverride : getDefaultFullVersion().get();
        boolean modrinthInScope = platformScope.equals("all") || platformScope.equals("modrinth");
        boolean curseforgeInScope = platformScope.equals("all") || platformScope.equals("curseforge");

        if (!modrinthInScope && !curseforgeInScope) {
            throw new GradleException(
                    "--platform must be modrinth, curseforge, or all — got '" + platformScope + "'");
        }

        Path projectCache = getCacheDirectory().get().getAsFile().toPath().getParent();
        PublishedVersionsCache cache = PublishedVersionsCache.open(projectCache);

        List<String> outcomes = new ArrayList<>();

        if (modrinthInScope) {
            outcomes.add(updateModrinth(version, cache));
        }
        if (curseforgeInScope) {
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

        List<String> existing = client.getVersionGameVersions(versionId);
        List<String> merged = computeMergedGameVersions(existing);
        client.patchVersionGameVersions(versionId, merged);
        return "Modrinth: updated version " + versionId + " → " + merged;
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
        int projectId = getCurseforgeProjectId().get();
        String fileIdStr = cache.get("curseforge", version);
        if (fileIdStr == null) {
            return "CurseForge: version '" + version
                    + "' not in cache; can't resolve file ID without re-publishing. "
                    + "Manual edit required at https://www.curseforge.com/minecraft/mc-mods/<your-slug>";
        }
        int fileId = Integer.parseInt(fileIdStr);

        CurseForgeClient client = new CurseForgeClient(getCurseforgeBaseUrl().get(), token);

        // For CF, the gameVersions list mixes MC + loader + Java IDs. For an UPDATE,
        // we don't have the existing list available cheaply — the upload-API has no
        // GET endpoint. So treat --add-version / --remove-version / --replace as if
        // they apply to the MC-version slugs ONLY, and always carry the fixed loader
        // + Java slugs alongside.
        List<String> mcSlugs = computeMergedGameVersions(List.of());  // empty existing
        List<String> allSlugs = new ArrayList<>(mcSlugs);
        allSlugs.addAll(getCurseforgeFixedSlugs().get());

        Map<String, Integer> resolved = client.lookupGameVersionIds(allSlugs);
        List<Integer> ids = new ArrayList<>(resolved.values());

        boolean ok = client.tryUpdateFileGameVersions(projectId, fileId, ids);
        if (ok) {
            return "CurseForge: updated file " + fileId + " → " + allSlugs;
        }
        return "CurseForge: API update of file " + fileId + " failed; "
                + "manual edit needed at https://www.curseforge.com/minecraft/mc-mods/<your-slug>. "
                + "Target version set: " + allSlugs;
    }

    /**
     * Merge {@code existing} with {@code addVersions} and {@code removeVersions} per the
     * task's CLI option semantics. {@code --replace} short-circuits the merge — the
     * resulting list is just the {@code --add-version} args.
     */
    private List<String> computeMergedGameVersions(List<String> existing) {
        if (replace) {
            return new ArrayList<>(new LinkedHashSet<>(addVersions));
        }
        Set<String> merged = new LinkedHashSet<>(existing);
        merged.addAll(addVersions);
        merged.removeAll(removeVersions);
        return new ArrayList<>(merged);
    }
}
