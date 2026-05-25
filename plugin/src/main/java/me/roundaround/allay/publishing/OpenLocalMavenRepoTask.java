package me.roundaround.allay.publishing;

import me.roundaround.allay.AllayTaskGroups;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Opens the consumer mod's Maven Local artifact directory in the OS's
 * default file explorer (SPEC §6). Useful after running
 * {@code publishToMavenLocal} when the developer wants to inspect what
 * actually got published, or to grab the JAR for manual sideloading
 * into a test environment.
 *
 * <p>Resolves to {@code {mavenLocal}/{groupId-as-path}/{modId}/{fullVersion}/}.
 * If that directory doesn't exist yet (consumer hasn't published), it
 * gets created so the file explorer has somewhere to land.
 */
@DisableCachingByDefault(because = "Opens a file-browser window; not a build output.")
public abstract class OpenLocalMavenRepoTask extends DefaultTask {

    public OpenLocalMavenRepoTask() {
        setGroup(AllayTaskGroups.PUBLISHING);
        setDescription("Opens the consumer's Maven Local artifact directory in the OS file explorer.");
    }

    /**
     * URL of the Maven Local repository, captured at config time from
     * {@code project.repositories.mavenLocal().getUrl()}. Stored as a
     * String so the task is configuration-cache friendly (URI itself
     * isn't always serializable cleanly).
     */
    @Input
    public abstract Property<String> getMavenLocalUrl();

    @Input
    public abstract Property<String> getGroupId();

    @Input
    public abstract Property<String> getModId();

    /** Full version: {@code {modVersion}+{minecraftVersion}}. */
    @Input
    public abstract Property<String> getFullVersion();

    @TaskAction
    public void open() throws IOException {
        URI repoUri = URI.create(getMavenLocalUrl().get());
        Path repoRoot = Paths.get(repoUri);
        Path artifactDir = repoRoot
                // Maven layout: groupId-as-path / artifactId / version /
                .resolve(getGroupId().get().replace('.', '/'))
                .resolve(getModId().get())
                .resolve(getFullVersion().get());

        Files.createDirectories(artifactDir);

        if (!Desktop.isDesktopSupported()) {
            throw new GradleException(
                    "Desktop API not supported on this platform — can't open '"
                            + artifactDir + "' in the file explorer. "
                            + "Open it manually.");
        }
        Desktop desktop = Desktop.getDesktop();
        if (!desktop.isSupported(Desktop.Action.OPEN)) {
            throw new GradleException(
                    "Desktop.Action.OPEN not supported on this platform — can't open '"
                            + artifactDir + "' in the file explorer. "
                            + "Open it manually.");
        }
        getLogger().lifecycle("Opening {} in file browser", artifactDir);
        desktop.open(artifactDir.toFile());
    }
}
