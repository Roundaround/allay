package me.roundaround.allay.game;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Downloads Mojang's {@code version_manifest_v2.json} with ETag caching
 * (step 1). On every invocation after the first, the previously
 * stored ETag is sent in {@code If-None-Match}; a {@code 304 Not Modified}
 * response means the cached body is current and is left in place.
 *
 * <p>Configuration-cache friendly: all I/O happens at task execution. The
 * URL is a {@link Property} with a convention pointing at Mojang's
 * well-known endpoint, overridable for testing.
 *
 * <p>The registering configurator pins this task always-stale
 * ({@code upToDateWhen(false)}): the ETag revalidation above is the whole
 * point, and Gradle's {@code UP-TO-DATE} short-circuit would otherwise skip
 * the action entirely once the outputs exist — leaving a newly-released
 * Minecraft version invisible until the cache is manually busted. The
 * revalidation is cheap (a {@code 304} when unchanged) and degrades to the
 * cached copy when {@code --offline} or the network is unreachable.
 */
public abstract class FetchVersionManifestTask extends DefaultTask {

    public static final String MANIFEST_URL =
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";

    public FetchVersionManifestTask() {
        setDescription("Downloads Mojang's version_manifest_v2.json (ETag-cached).");
        getManifestUrl().convention(MANIFEST_URL);
        getOffline().convention(false);
    }

    @Input
    public abstract Property<String> getManifestUrl();

    /** Set from Gradle's {@code --offline} flag; skips the network when a cached manifest exists. */
    @Input
    @Optional
    public abstract Property<Boolean> getOffline();

    @OutputFile
    public abstract RegularFileProperty getOutputFile();

    @OutputFile
    public abstract RegularFileProperty getEtagFile();

    @TaskAction
    public void fetch() throws IOException, InterruptedException {
        Path output = getOutputFile().get().getAsFile().toPath();
        Path etagFile = getEtagFile().get().getAsFile().toPath();
        Files.createDirectories(output.getParent());

        boolean haveCache = Files.exists(output);

        // --offline: never touch the network; reuse the cache or fail loudly.
        if (Boolean.TRUE.equals(getOffline().getOrElse(false))) {
            if (haveCache) {
                getLogger().info("Offline: reusing cached Mojang version manifest");
                return;
            }
            throw new GradleException(
                    "Offline and no cached Mojang version manifest at " + output
                            + " — run once online to populate the cache.");
        }

        String etag = (Files.exists(etagFile) && haveCache)
                ? Files.readString(etagFile).trim()
                : null;

        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(getManifestUrl().get()))
                .GET()
                .timeout(Duration.ofMinutes(2));
        if (etag != null && !etag.isEmpty()) {
            builder.header("If-None-Match", etag);
        }

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
        HttpResponse<byte[]> response;
        try {
            response = client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException | InterruptedException e) {
            // Network unreachable but not --offline: a stale manifest beats a failed build.
            if (haveCache) {
                getLogger().warn(
                        "Could not refresh Mojang version manifest ({}); reusing cached copy",
                        e.getMessage());
                return;
            }
            throw new GradleException(
                    "Failed to fetch Mojang version manifest and no cached copy exists: "
                            + e.getMessage(), e);
        }
        int status = response.statusCode();

        if (status == 304) {
            getLogger().info("Mojang version manifest is up-to-date (304 Not Modified)");
            return;
        }
        if (status != 200) {
            throw new GradleException("Failed to fetch Mojang version manifest: HTTP " + status);
        }

        Files.write(output, response.body());
        response.headers().firstValue("ETag").ifPresent(newEtag -> writeEtagSafely(etagFile, newEtag));
        getLogger().lifecycle("Fetched Mojang version manifest ({} bytes)", response.body().length);
    }

    private void writeEtagSafely(Path etagFile, String etag) {
        try {
            Files.writeString(etagFile, etag);
        } catch (IOException e) {
            getLogger().warn("Failed to persist ETag for version manifest: {}", e.getMessage());
        }
    }
}
