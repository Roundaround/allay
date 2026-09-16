package me.roundaround.allay.publish;

import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.publish.description.DescriptionHost;
import me.roundaround.allay.publish.description.DescriptionRenderer;
import me.roundaround.allay.publish.description.DescriptionTokens;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Workflow 3, offline half: renders the description source once per host into
 * {@code {buildDir}/release/{host}-description.md} and stops there. No
 * credentials, no network, no {@code assemble} dependency — it is the task to
 * run when the goal is a clean file to paste into a web form, which is the
 * only route CurseForge offers and a useful sanity check before a Modrinth
 * upload.
 *
 * <p>Unlike the two {@code update*Description} tasks this is a real cacheable
 * transform: same markdown in, same markdown out, so Gradle can skip it when
 * the source has not changed.
 */
public abstract class RenderDescriptionsTask extends DefaultTask implements DescriptionTokens {

    public RenderDescriptionsTask() {
        setGroup(AllayTaskGroups.PUBLISHING);
        setDescription("Renders the description source to one paste-ready markdown file per mod-hosting "
                + "platform (workflow 3, offline). No credentials or network needed.");
    }

    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    @Optional
    public abstract RegularFileProperty getDescriptionFile();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void render() throws IOException {
        if (!getDescriptionFile().isPresent()) {
            throw new GradleException(
                    "release.descriptionFile is not set and no DESCRIPTION.md or README.md exists at the "
                            + "project root. Create a DESCRIPTION.md before rendering.");
        }
        Path source = getDescriptionFile().get().getAsFile().toPath();
        if (!Files.isRegularFile(source)) {
            throw new GradleException("Description file '" + source + "' does not exist.");
        }

        Map<String, String> bindings = bindings();
        String raw = Files.readString(source);
        Path outDir = getOutputDirectory().get().getAsFile().toPath();
        Files.createDirectories(outDir);

        List<String> written = new ArrayList<>();
        for (DescriptionHost host : DescriptionHost.values()) {
            Path target = outDir.resolve(host.descriptionFileName());
            String rendered = DescriptionRenderer.render(raw, host, bindings);
            Files.writeString(target, rendered);
            written.add(target + " (" + rendered.length() + " chars)");
        }
        getLogger().lifecycle("Rendered {} from {}:\n  {}",
                getModName().get(), source.getFileName(), String.join("\n  ", written));
    }
}
