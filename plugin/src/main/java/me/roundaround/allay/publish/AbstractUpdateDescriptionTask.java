package me.roundaround.allay.publish;

import me.roundaround.allay.AllayTaskGroups;

import me.roundaround.allay.publish.description.DescriptionRenderer;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Workflow 3 (description refresh) shared base. Reads the markdown source,
 * applies the trim-marker + token-expansion pipeline (see
 * {@link DescriptionRenderer}), and hands the rendered body to the per-host
 * subclass ({@code updateModrinthDescription} uploads it;
 * {@code updateCurseForgeDescription} writes it to disk since CurseForge has
 * no project-body endpoint). Independent from {@code assemble} — runs against
 * a markdown file that lives in source.
 *
 * <p>{@code --preview} prints the post-pipeline body and where it would go,
 * with no network or credentials — the render pipeline is exactly the part
 * worth eyeballing before pushing it live.
 */
@DisableCachingByDefault(because = "Network call — must run every invocation")
public abstract class AbstractUpdateDescriptionTask extends DefaultTask {

    protected AbstractUpdateDescriptionTask() {
        setGroup(AllayTaskGroups.PUBLISHING);
    }

    // Read directly by subclasses; no getter — a getter would register an unannotated
    // `preview` input property and fail Gradle's task validation.
    protected boolean preview = false;

    @Option(option = "preview",
            description = "Dry run: print the rendered description + where it would go "
                    + "(no network, no credentials needed).")
    public void setPreview(boolean preview) {
        this.preview = preview;
    }

    /**
     * Markdown source — typically {@code README.md} at the project root.
     * Optional: when the platform is unconfigured the task short-circuits
     * before reading the file (so a project that never publishes mod-hosting
     * can still register the task without a README).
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

    /** Render the description source through the trim-marker + token pipeline. Throws if the file is missing. */
    protected String renderDescription() throws IOException {
        if (!getDescriptionFile().isPresent()) {
            throw new GradleException(
                    "release.descriptionFile is not set and no README.md exists at the project root. "
                            + "Set one before refreshing the description.");
        }
        Path source = getDescriptionFile().get().getAsFile().toPath();
        if (!Files.isRegularFile(source)) {
            throw new GradleException(
                    "Description file '" + source + "' does not exist. "
                            + "Set release.descriptionFile or create a README.md at the project root.");
        }
        return render(Files.readString(source));
    }

    /** Rendered body for {@code --preview}, or {@code null} when no source file exists (preview never throws). */
    protected String renderForPreview() throws IOException {
        if (!getDescriptionFile().isPresent()) {
            return null;
        }
        Path source = getDescriptionFile().get().getAsFile().toPath();
        return Files.isRegularFile(source) ? render(Files.readString(source)) : null;
    }

    private String render(String raw) {
        Map<String, String> bindings = DescriptionRenderer.buildBindings(
                getGroupId().get(),
                getModId().get(),
                getModName().get(),
                getVersion().get(),
                getMinecraftVersion().get(),
                getFullVersion().get());
        return DescriptionRenderer.render(raw, bindings);
    }
}
