package me.roundaround.allay.game;

import com.google.gson.Gson;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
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
 * Downloads the client and server JARs for the version metadata's
 * declared coordinates, SHA-1 verified (SPEC §5.15 step 3).
 *
 * <p>Both JARs are downloaded unconditionally — server is small and may be
 * needed by the run-config generator's server profile, and Mojang's CDN
 * caches both anyway.
 */
public abstract class FetchGameJarsTask extends DefaultTask {

    public FetchGameJarsTask() {
        setGroup("Allay");
        setDescription("Downloads the client and server JARs from Mojang's CDN (SHA-1 verified).");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getVersionMetadataFile();

    @OutputFile
    public abstract RegularFileProperty getClientJarFile();

    @OutputFile
    public abstract RegularFileProperty getServerJarFile();

    @TaskAction
    public void fetch() throws IOException, InterruptedException {
        Path metadataPath = getVersionMetadataFile().get().getAsFile().toPath();
        VersionMetadata metadata = new Gson().fromJson(Files.readString(metadataPath), VersionMetadata.class);
        if (metadata.downloads() == null
                || metadata.downloads().client() == null
                || metadata.downloads().server() == null) {
            throw new GradleException(
                    "Version metadata at " + metadataPath + " is missing downloads.client / downloads.server.");
        }

        MojangDownloader downloader = new MojangDownloader();

        Path clientPath = getClientJarFile().get().getAsFile().toPath();
        VersionMetadata.Download client = metadata.downloads().client();
        downloader.downloadVerified(URI.create(client.url()), client.sha1(), clientPath);

        Path serverPath = getServerJarFile().get().getAsFile().toPath();
        VersionMetadata.Download server = metadata.downloads().server();
        downloader.downloadVerified(URI.create(server.url()), server.sha1(), serverPath);

        getLogger().lifecycle("Fetched game JARs: client {} bytes, server {} bytes",
                Files.size(clientPath), Files.size(serverPath));
    }
}
