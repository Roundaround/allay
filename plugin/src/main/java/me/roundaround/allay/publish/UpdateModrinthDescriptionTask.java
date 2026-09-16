package me.roundaround.allay.publish;

import me.roundaround.allay.publish.description.DescriptionHost;
import me.roundaround.allay.publish.modrinth.ModrinthClient;
import org.gradle.api.GradleException;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.util.List;

/**
 * Workflow 3 for Modrinth: {@code PATCH /v2/project/{id}} with the rendered
 * {@code body}. Strict — a configured projectId with a missing token fails.
 * The same body is also written to {@code build/release/modrinth-description.md}
 * so the upload always leaves an inspectable artifact behind.
 * See {@link AbstractUpdateDescriptionTask}.
 */
@DisableCachingByDefault(because = "Network call — must run every invocation")
public abstract class UpdateModrinthDescriptionTask extends AbstractUpdateDescriptionTask {

    public UpdateModrinthDescriptionTask() {
        setDescription("Refreshes the Modrinth project body from the description source (workflow 3).");
    }

    @Input
    @Optional
    public abstract Property<String> getModrinthProjectId();

    @Internal
    public abstract Property<String> getModrinthToken();

    @Input
    public abstract Property<String> getModrinthBaseUrl();

    @Override
    protected DescriptionHost host() {
        return DescriptionHost.MODRINTH;
    }

    @TaskAction
    public void update() throws IOException, InterruptedException {
        boolean configured = getModrinthProjectId().isPresent() && !getModrinthProjectId().get().isBlank();
        if (preview) {
            getLogger().lifecycle(renderPreview(configured));
            return;
        }
        if (!configured) {
            getLogger().lifecycle("Modrinth: projectId not set — description refresh skipped.");
            return;
        }
        String token = getModrinthToken().getOrElse("");
        if (token.isBlank()) {
            throw new GradleException(
                    "Modrinth projectId is set but modrinth_token is missing — cannot refresh description.");
        }

        String rendered = renderAndWrite();
        ModrinthClient client = new ModrinthClient(getModrinthBaseUrl().get(), token);
        client.patchProjectBody(getModrinthProjectId().get(), rendered);
        getLogger().lifecycle("Modrinth: project body refreshed ({} chars). Rendered copy at {}.",
                rendered.length(), outputFile());
    }

    // Package-private for direct unit coverage of the --preview output.
    String renderPreview(boolean configured) throws IOException {
        String body = renderForPreview();
        List<PublishPreview.Row> rows = List.of(
                new PublishPreview.Row("Project ID",
                        configured ? getModrinthProjectId().get() : "(unset — would skip)"),
                new PublishPreview.Row("API", getModrinthBaseUrl().get()),
                new PublishPreview.Row("Endpoint", "PATCH /project/{id} (body)"),
                new PublishPreview.Row("Rendered copy", outputFile().toString()),
                new PublishPreview.Row("Rendered body",
                        body == null ? "(no description file set)" : body));
        return PublishPreview.render("Modrinth description · dry run (no upload)", rows);
    }
}
