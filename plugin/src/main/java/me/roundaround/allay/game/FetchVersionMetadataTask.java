package me.roundaround.allay.game;

import com.google.gson.Gson;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Downloads the per-version metadata JSON pointed at by the cached version
 * manifest, with SHA-1 verification (SPEC §5.15 step 2).
 *
 * <p>Inputs:
 * <ul>
 *   <li>{@link #getManifestFile()} — output of {@link FetchVersionManifestTask}.</li>
 *   <li>{@link #getMinecraftVersion()} — the version id to resolve, e.g. {@code "26.1"}.</li>
 * </ul>
 *
 * <p>Output: per-version JSON at the path declared via {@link #getOutputFile()}
 * (conventionally {@code {gameCache}/versions/{id}/version.json}).
 */
public abstract class FetchVersionMetadataTask extends DefaultTask {

    public FetchVersionMetadataTask() {
        setGroup("Allay");
        setDescription("Downloads the per-version metadata JSON for minecraft_version (SHA-1 verified).");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getManifestFile();

    @Input
    public abstract Property<String> getMinecraftVersion();

    @OutputFile
    public abstract RegularFileProperty getOutputFile();

    @TaskAction
    public void fetch() throws IOException, InterruptedException {
        Path manifestPath = getManifestFile().get().getAsFile().toPath();
        String json = Files.readString(manifestPath);
        MojangManifest manifest = new Gson().fromJson(json, MojangManifest.class);

        String version = getMinecraftVersion().get();
        MojangManifest.VersionEntry entry = manifest.findVersion(version)
                .orElseThrow(() -> new GradleException(
                        "Minecraft version '" + version + "' is not in the Mojang version manifest."
                                + " Available 'release' versions: see " + manifestPath));

        Path output = getOutputFile().get().getAsFile().toPath();
        new MojangDownloader().downloadVerified(URI.create(entry.url()), entry.sha1(), output);

        getLogger().lifecycle("Fetched Mojang version metadata for {} ({} bytes)",
                version, Files.size(output));
    }
}
