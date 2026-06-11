package me.roundaround.allay.publish;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Workflow 3 for CurseForge. The upload API has no project-body PATCH
 * endpoint, so the rendered markdown is written to
 * {@code {buildDir}/release/curseforge-description.md} and the task logs the
 * project URL + paste instructions. Not a failure — it succeeds with a
 * warning. See {@link AbstractUpdateDescriptionTask}.
 */
@DisableCachingByDefault(because = "Writes the rendered body every invocation")
public abstract class UpdateCurseForgeDescriptionTask extends AbstractUpdateDescriptionTask {

    public UpdateCurseForgeDescriptionTask() {
        setDescription("Renders the description for CurseForge to disk for manual paste "
                + "(no project-body API exists) — workflow 3.");
    }

    @Input
    @Optional
    public abstract Property<Integer> getCurseforgeProjectId();

    /** {@code {buildDir}/release/} directory — sink for the rendered markdown. */
    @Internal
    public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void update() throws IOException {
        boolean configured = getCurseforgeProjectId().isPresent();
        if (preview) {
            getLogger().lifecycle(renderPreview(configured));
            return;
        }
        if (!configured) {
            getLogger().lifecycle("CurseForge: projectId not set — description refresh skipped.");
            return;
        }

        String rendered = renderDescription();
        Path target = outputFile();
        Files.createDirectories(target.getParent());
        Files.writeString(target, rendered);

        getLogger().warn(
                "CurseForge: no API endpoint for project-body refresh. "
                        + "Rendered description written to {}. "
                        + "Paste it into the 'Description' field of project {} at "
                        + "https://www.curseforge.com/minecraft/mc-mods/<your-slug>/edit (Description tab).",
                target, getCurseforgeProjectId().get());
    }

    private Path outputFile() {
        return getOutputDirectory().get().getAsFile().toPath().resolve("curseforge-description.md");
    }

    // Package-private for direct unit coverage of the --preview output.
    String renderPreview(boolean configured) throws IOException {
        String body = renderForPreview();
        List<PublishPreview.Row> rows = List.of(
                new PublishPreview.Row("Project ID",
                        configured ? String.valueOf(getCurseforgeProjectId().get()) : "(unset — would skip)"),
                new PublishPreview.Row("Destination", "write to " + outputFile() + " (no API; paste manually)"),
                new PublishPreview.Row("Rendered body",
                        body == null ? "(no description file set)" : body));
        return PublishPreview.render("CurseForge description · dry run (no write)", rows);
    }
}
