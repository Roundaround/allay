package me.roundaround.allay.game;

import com.google.gson.Gson;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Downloads the asset index JSON pointed at by the version metadata's
 * {@code assetIndex} block (SPEC §5.15 step 5). Output lives at
 * {@code {gameCache}/assets/indexes/{indexId}.json}.
 *
 * <p>The output path is named by the asset index id, which isn't known
 * until the version metadata has been parsed, so the property is
 * {@link OutputDirectory @OutputDirectory} on the shared
 * {@code assets/indexes/} dir rather than {@link org.gradle.api.tasks.OutputFile @OutputFile}
 * on a specific path. The task internally checks for an existing
 * correctly-hashed file and skips the download when present, so repeat
 * runs are cheap regardless of Gradle's UP-TO-DATE decision.
 */
public abstract class FetchAssetIndexTask extends DefaultTask {

    public FetchAssetIndexTask() {
        setGroup("Allay");
        setDescription("Downloads the Mojang asset index JSON for the configured version (SHA-1 verified).");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getVersionMetadataFile();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void fetch() throws IOException, InterruptedException {
        Path metadataPath = getVersionMetadataFile().get().getAsFile().toPath();
        VersionMetadata meta = new Gson().fromJson(Files.readString(metadataPath), VersionMetadata.class);

        VersionMetadata.AssetIndex assetIndex = meta.assetIndex();
        if (assetIndex == null) {
            throw new GradleException(
                    "Version metadata at " + metadataPath + " is missing the assetIndex block.");
        }

        Path outputDir = getOutputDirectory().get().getAsFile().toPath();
        Files.createDirectories(outputDir);
        Path target = outputDir.resolve(assetIndex.id() + ".json");

        if (alreadyCorrect(target, assetIndex.sha1())) {
            getLogger().info("Asset index {} already cached at {}", assetIndex.id(), target);
            return;
        }

        new MojangDownloader().downloadVerified(URI.create(assetIndex.url()), assetIndex.sha1(), target);
        getLogger().lifecycle("Fetched asset index {} ({} bytes)", assetIndex.id(), Files.size(target));
    }

    private static boolean alreadyCorrect(Path target, String expectedSha1) throws IOException {
        if (!Files.exists(target)) {
            return false;
        }
        return MojangDownloader.sha1Hex(Files.readAllBytes(target)).equalsIgnoreCase(expectedSha1);
    }
}
