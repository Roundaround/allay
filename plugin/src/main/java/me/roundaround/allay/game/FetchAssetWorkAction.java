package me.roundaround.allay.game;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.workers.WorkAction;
import org.gradle.workers.WorkParameters;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Single-asset downloader run inside the Gradle Worker API. The bulk task
 * ({@link FetchAssetsTask}) submits one work unit per asset; Gradle
 * dispatches them across its worker pool for parallelism.
 *
 * <p>The actual download logic is extracted to {@link #fetchOne} so it
 * can be exercised directly in unit tests without spinning up a real
 * worker queue.
 */
public abstract class FetchAssetWorkAction implements WorkAction<FetchAssetWorkAction.Params> {

    public interface Params extends WorkParameters {
        Property<String> getHash();

        Property<String> getBaseUrl();

        DirectoryProperty getObjectsDirectory();
    }

    @Override
    public void execute() {
        Params params = getParameters();
        String hash = params.getHash().get();
        String baseUrl = params.getBaseUrl().get();
        Path objectsDir = params.getObjectsDirectory().get().getAsFile().toPath();

        try {
            fetchOne(hash, baseUrl, objectsDir);
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException("Failed to fetch asset " + hash, e);
        }
    }

    /**
     * Download a single asset to its content-addressed location, skipping
     * the network request when an existing file already hashes to the
     * expected value. Visible to tests so the meat of the worker can be
     * verified without a live worker queue.
     */
    static void fetchOne(String hash, String baseUrl, Path objectsDir)
            throws IOException, InterruptedException {
        if (hash == null || hash.length() < 2) {
            throw new IllegalArgumentException("Invalid asset hash: " + hash);
        }
        String prefix = hash.substring(0, 2);
        Path target = objectsDir.resolve(prefix).resolve(hash);

        if (Files.exists(target)
                && MojangDownloader.sha1Hex(Files.readAllBytes(target)).equalsIgnoreCase(hash)) {
            return;
        }

        URI url = URI.create(baseUrl + "/" + prefix + "/" + hash);
        new MojangDownloader().downloadVerified(url, hash, target);
    }
}
