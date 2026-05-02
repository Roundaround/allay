package me.roundaround.allay.game;

import com.google.gson.Gson;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.workers.WorkQueue;
import org.gradle.workers.WorkerExecutor;

import javax.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Downloads every asset object referenced by the asset index in parallel
 * via Gradle's Worker API (SPEC §5.15 step 6). Each object is content-
 * addressed by its SHA-1 and lands at
 * {@code {gameCache}/assets/objects/{prefix}/{hash}}.
 *
 * <p>The work submission is one unit per asset. Worker execution is
 * {@code noIsolation} — these are I/O-bound network downloads, classpath
 * isolation buys nothing here and would just slow startup.
 *
 * <p>The Mojang CDN base URL is a property with a convention so tests can
 * point it at a localhost server without having to monkey-patch DNS.
 */
public abstract class FetchAssetsTask extends DefaultTask {

    public static final String DEFAULT_BASE_URL = "https://resources.download.minecraft.net";

    public FetchAssetsTask() {
        setGroup("Allay");
        setDescription("Downloads asset objects in parallel via the Worker API (SHA-1 verified).");
        getBaseUrl().convention(DEFAULT_BASE_URL);
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getAssetIndexFile();

    @Input
    public abstract Property<String> getBaseUrl();

    @OutputDirectory
    public abstract DirectoryProperty getObjectsDirectory();

    @Inject
    public abstract WorkerExecutor getWorkerExecutor();

    @TaskAction
    public void fetch() throws IOException {
        Path indexPath = getAssetIndexFile().get().getAsFile().toPath();
        AssetIndex index = new Gson().fromJson(Files.readString(indexPath), AssetIndex.class);
        if (index.objects() == null) {
            getLogger().lifecycle("Asset index has no objects; nothing to fetch");
            return;
        }

        Path objectsDir = getObjectsDirectory().get().getAsFile().toPath();
        Files.createDirectories(objectsDir);

        String baseUrl = getBaseUrl().get();
        WorkQueue queue = getWorkerExecutor().noIsolation();
        int submitted = 0;
        for (Map.Entry<String, AssetIndex.AssetObject> entry : index.objects().entrySet()) {
            String hash = entry.getValue().hash();
            queue.submit(FetchAssetWorkAction.class, params -> {
                params.getHash().set(hash);
                params.getBaseUrl().set(baseUrl);
                params.getObjectsDirectory().set(objectsDir.toFile());
            });
            submitted++;
        }

        getLogger().lifecycle("Submitted {} asset downloads to the worker pool", submitted);
        // Workers run in parallel; failures propagate when the queue drains
        // at task action exit.
    }
}
