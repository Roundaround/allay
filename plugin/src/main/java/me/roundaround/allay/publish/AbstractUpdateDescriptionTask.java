package me.roundaround.allay.publish;

import me.roundaround.allay.AllayTaskGroups;

import me.roundaround.allay.publish.description.DescriptionHost;
import me.roundaround.allay.publish.description.DescriptionRenderer;
import me.roundaround.allay.publish.description.DescriptionTokens;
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
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Workflow 3 (description refresh) shared base. Reads the markdown source,
 * applies the trim-marker + host-scope + flavor + token pipeline (see
 * {@link DescriptionRenderer}), and hands the rendered body to the per-host
 * subclass ({@code updateModrinthDescription} uploads it;
 * {@code updateCurseForgeDescription} stops at the file since CurseForge has
 * no project-body endpoint). Independent from {@code assemble} — runs against
 * a markdown file that lives in source.
 *
 * <p>Every invocation writes the rendered body to
 * {@code {buildDir}/release/{host}-description.md} regardless of what the
 * subclass then does with it. That file is the paste artifact: whatever a
 * platform cannot accept over its API, the maintainer copies from a clean
 * rendered file, never from the marked-up source.
 *
 * <p>{@code --preview} prints the post-pipeline body and where it would go,
 * with no network, no credentials, and no write — the render pipeline is
 * exactly the part worth eyeballing before pushing it live.
 */
@DisableCachingByDefault(because = "Network call — must run every invocation")
public abstract class AbstractUpdateDescriptionTask extends DefaultTask implements DescriptionTokens {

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
     * Markdown source — {@code DESCRIPTION.md} at the project root by
     * convention, else {@code README.md}. Optional: when the platform is
     * unconfigured the task short-circuits before reading the file (so a
     * project that never publishes mod-hosting can still register the task
     * with neither file present).
     */
    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    @Optional
    public abstract RegularFileProperty getDescriptionFile();

    /** {@code {buildDir}/release/} directory — sink for the rendered markdown. */
    @Internal
    public abstract DirectoryProperty getOutputDirectory();

    /** Which platform's markers and flavor this task renders for. */
    protected abstract DescriptionHost host();

    /** Render the description source. Throws if the file is missing. */
    protected String renderDescription() throws IOException {
        if (!getDescriptionFile().isPresent()) {
            throw new GradleException(
                    "release.descriptionFile is not set and no DESCRIPTION.md or README.md exists at the "
                            + "project root. Set one before refreshing the description.");
        }
        Path source = getDescriptionFile().get().getAsFile().toPath();
        if (!Files.isRegularFile(source)) {
            throw new GradleException(
                    "Description file '" + source + "' does not exist. "
                            + "Set release.descriptionFile or create a DESCRIPTION.md at the project root.");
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

    /** Render and write the paste artifact, returning the body. */
    protected String renderAndWrite() throws IOException {
        String rendered = renderDescription();
        Path target = outputFile();
        Files.createDirectories(target.getParent());
        Files.writeString(target, rendered);
        return rendered;
    }

    protected Path outputFile() {
        return getOutputDirectory().get().getAsFile().toPath().resolve(host().descriptionFileName());
    }

    private String render(String raw) {
        return DescriptionRenderer.render(raw, host(), bindings());
    }
}
