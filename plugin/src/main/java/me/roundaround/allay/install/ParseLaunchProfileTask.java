package me.roundaround.allay.install;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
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
 * Reads a production install's launch profile (the loader's
 * {@code versions/<id>/<id>.json} plus its {@code inheritsFrom} chain)
 * and emits two siblings under the consumer project's Allay cache:
 *
 * <ul>
 *   <li>{@code launch-profile.json} — full {@link LaunchProfile} record
 *       (mainClass, jvmArgs, gameArgs, classpath, vanillaMinecraftJar).
 *       Consumed by the runClient/runServer launch wiring.</li>
 *   <li>{@code launch-classpath.txt} — one absolute jar path per line.
 *       Cheap input for Gradle file-collection consumers (compile +
 *       runtime classpath wiring).</li>
 * </ul>
 *
 * Both files share the same task output to keep parse work cached
 * together; consumers pick whichever shape they need.
 */
public abstract class ParseLaunchProfileTask extends DefaultTask {

    public ParseLaunchProfileTask() {
        setDescription(
                "Parse the production install's launch profile JSON (loader + inheritsFrom "
                        + "chain), apply OS rules, emit a merged manifest + classpath list.");
    }

    /**
     * Production install directory written by
     * {@link InstallLoaderHeadlessTask}.
     */
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getInstallDirectory();

    /**
     * Loader profile id — the directory name under
     * {@code <install>/versions/}, e.g. {@code neoforge-26.1.2.41-beta}
     * or {@code 26.1-forge-62.0.9}.
     */
    @Input
    public abstract Property<String> getLoaderProfileId();

    /**
     * Allay's cached vanilla {@code version.json} for the game version.
     * Source of the vanilla JVM + game args when the installer didn't
     * write the parent profile JSON (Fabric, Forge).
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getVanillaProfileFile();

    @OutputFile
    public abstract RegularFileProperty getManifestFile();

    @OutputFile
    public abstract RegularFileProperty getClasspathFile();

    @TaskAction
    public void parse() throws IOException {
        Path installDir = getInstallDirectory().get().getAsFile().toPath();
        String profileId = getLoaderProfileId().get();

        LaunchProfile profile = LaunchProfileReader.read(
                installDir, profileId, getVanillaProfileFile().get().getAsFile().toPath());

        Path manifestPath = getManifestFile().get().getAsFile().toPath();
        Files.createDirectories(manifestPath.getParent());
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        Files.writeString(manifestPath, gson.toJson(Map.of(
                "mainClass", profile.mainClass(),
                "jvmArgs", profile.jvmArgs(),
                "gameArgs", profile.gameArgs(),
                "classpath", profile.classpath().stream().map(Path::toString).toList(),
                "vanillaMinecraftJar", profile.vanillaMinecraftJar().toString())));

        Path classpathPath = getClasspathFile().get().getAsFile().toPath();
        List<String> lines = new ArrayList<>();
        for (Path p : profile.classpath()) {
            lines.add(p.toString());
        }
        Files.write(classpathPath, lines);

        getLogger().lifecycle(
                "Allay: parsed launch profile {} ({} classpath entries, mainClass={})",
                profileId, profile.classpath().size(), profile.mainClass());
    }
}
