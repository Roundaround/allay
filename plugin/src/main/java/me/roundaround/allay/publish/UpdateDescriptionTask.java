package me.roundaround.allay.publish;

import me.roundaround.allay.AllayTaskGroups;

import me.roundaround.allay.publish.description.DescriptionRenderer;
import me.roundaround.allay.publish.modrinth.ModrinthClient;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Workflow 3 (description refresh) for SPEC §5.14. Reads the markdown
 * source, applies the trim-markers + token-expansion pipeline (see
 * {@link DescriptionRenderer}), and uploads to each configured platform.
 * Independent from {@code assemble} — runs against a markdown file that
 * lives in source.
 *
 * <p>Per-platform behavior:
 *
 * <ul>
 *   <li><strong>Modrinth:</strong> {@code PATCH /v2/project/{id}} with
 *       the rendered {@code body} field. Strict — failures throw.</li>
 *   <li><strong>CurseForge:</strong> the upload API has no
 *       project-body PATCH endpoint, so the rendered markdown is
 *       written to {@code {buildDir}/release/curseforge-description.md}
 *       and the task logs the project URL + paste instructions. NOT
 *       a failure — workflow 3 succeeds with a warning.</li>
 * </ul>
 */
@DisableCachingByDefault(because = "Network call — must run every invocation")
public abstract class UpdateDescriptionTask extends DefaultTask {

    public UpdateDescriptionTask() {
        setGroup(AllayTaskGroups.PUBLISHING);
        setDescription("Refreshes each configured platform's project body from the markdown source (SPEC §5.14, workflow 3).");
    }

    /**
     * Markdown source — typically {@code README.md} at the project root.
     * Optional: when both platforms are unconfigured, the task short-
     * circuits before reading the file (so a project that never publishes
     * mod-hosting can still register the task without a README).
     */
    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    @Optional
    public abstract RegularFileProperty getDescriptionFile();

    /** Token bindings used by {@link DescriptionRenderer#buildBindings}. */
    @Input
    public abstract Property<String> getGroupId();

    @Input
    public abstract Property<String> getModId();

    @Input
    public abstract Property<String> getModName();

    @Input
    public abstract Property<String> getVersion();

    @Input
    public abstract Property<String> getMinecraftVersion();

    @Input
    public abstract Property<String> getFullVersion();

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

    /** {@code {buildDir}/release/} directory — sink for the CurseForge fallback file. */
    @Internal
    public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void update() throws IOException, InterruptedException {
        boolean modrinthConfigured = getModrinthProjectId().isPresent()
                && !getModrinthProjectId().get().isBlank();
        boolean curseforgeConfigured = getCurseforgeProjectId().isPresent();

        if (!modrinthConfigured && !curseforgeConfigured) {
            getLogger().lifecycle(
                    "Modrinth: projectId not set — description refresh skipped.\n"
                            + "CurseForge: projectId not set — description refresh skipped.");
            return;
        }

        // At least one platform configured — now we need the description file.
        if (!getDescriptionFile().isPresent()) {
            throw new GradleException(
                    "release.descriptionFile is not set and no README.md exists at the project root. "
                            + "Set one before running updateDescription.");
        }
        Path source = getDescriptionFile().get().getAsFile().toPath();
        if (!Files.isRegularFile(source)) {
            throw new GradleException(
                    "Description file '" + source + "' does not exist. "
                            + "Set release.descriptionFile or create a README.md at the project root.");
        }

        String raw = Files.readString(source);
        Map<String, String> bindings = DescriptionRenderer.buildBindings(
                getGroupId().get(),
                getModId().get(),
                getModName().get(),
                getVersion().get(),
                getMinecraftVersion().get(),
                getFullVersion().get());
        String rendered = DescriptionRenderer.render(raw, bindings);

        if (modrinthConfigured) {
            updateModrinth(rendered);
        }
        if (curseforgeConfigured) {
            updateCurseforge(rendered);
        }
    }

    private void updateModrinth(String rendered) throws IOException, InterruptedException {
        if (!getModrinthProjectId().isPresent() || getModrinthProjectId().get().isBlank()) {
            getLogger().lifecycle("Modrinth: projectId not set — description refresh skipped.");
            return;
        }
        String token = getModrinthToken().getOrElse("");
        if (token.isBlank()) {
            throw new GradleException(
                    "Modrinth projectId is set but modrinth_token is missing — cannot refresh description.");
        }

        ModrinthClient client = new ModrinthClient(getModrinthBaseUrl().get(), token);
        client.patchProjectBody(getModrinthProjectId().get(), rendered);
        getLogger().lifecycle("Modrinth: project body refreshed ({} chars).", rendered.length());
    }

    private void updateCurseforge(String rendered) throws IOException {
        if (!getCurseforgeProjectId().isPresent()) {
            getLogger().lifecycle("CurseForge: projectId not set — description refresh skipped.");
            return;
        }

        // CF's upload API has no project-body endpoint. Per SPEC §5.14 workflow 3
        // CurseForge clause: write the rendered markdown to disk + log paste-instructions
        // pointing at the project page.
        Path target = getOutputDirectory().get().getAsFile().toPath()
                .resolve("curseforge-description.md");
        Files.createDirectories(target.getParent());
        Files.writeString(target, rendered);

        getLogger().warn(
                "CurseForge: no API endpoint for project-body refresh. "
                        + "Rendered description written to {}. "
                        + "Paste it into the 'Description' field of project {} at "
                        + "https://www.curseforge.com/minecraft/mc-mods/<your-slug>/edit (Description tab).",
                target, getCurseforgeProjectId().get());
    }
}
