package me.roundaround.allay.game;

import com.google.gson.Gson;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Resolves and downloads the library JARs declared in version metadata,
 * filtered through Mojang's per-platform inclusion rules (SPEC §5.15
 * step 4).
 *
 * <p>Each library lands at {@code {librariesDir}/{artifact.path}} so the
 * directory mirrors a Maven repo layout (Mojang's launcher uses the same
 * convention). Native JARs — identified by {@code "natives-"} in either
 * the library name or artifact path — are listed in a sidecar text file
 * for {@link ExtractNativesTask} to consume; native JARs are downloaded
 * the same as any other library so the consumer gets a single resolution
 * pass.
 *
 * <p>OS detection runs at task execution time via
 * {@link RuleEvaluator.OsInfo#current()}. Cross-OS rebuilds will
 * naturally re-resolve because the on-disk content changes.
 */
public abstract class ResolveGameLibrariesTask extends DefaultTask {

    public ResolveGameLibrariesTask() {
        setGroup("Allay");
        setDescription("Downloads platform-allowed Mojang library JARs (SHA-1 verified).");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getVersionMetadataFile();

    @OutputDirectory
    public abstract DirectoryProperty getLibrariesDirectory();

    @OutputFile
    public abstract RegularFileProperty getNativeJarsListFile();

    @TaskAction
    public void resolve() throws IOException, InterruptedException {
        Path metadataPath = getVersionMetadataFile().get().getAsFile().toPath();
        VersionMetadata meta = new Gson().fromJson(Files.readString(metadataPath), VersionMetadata.class);
        Path libsDir = getLibrariesDirectory().get().getAsFile().toPath();
        Files.createDirectories(libsDir);
        Path manifest = getNativeJarsListFile().get().getAsFile().toPath();
        Files.createDirectories(manifest.getParent());

        if (meta.libraries() == null) {
            Files.writeString(manifest, "");
            getLogger().lifecycle("Version metadata declares no libraries");
            return;
        }

        RuleEvaluator.OsInfo os = RuleEvaluator.OsInfo.current();
        MojangDownloader downloader = new MojangDownloader();
        List<String> nativeJarPaths = new ArrayList<>();
        int allowed = 0;

        for (VersionMetadata.Library lib : meta.libraries()) {
            if (!RuleEvaluator.isAllowed(lib.rules(), os)) {
                continue;
            }
            if (lib.downloads() == null || lib.downloads().artifact() == null) {
                continue;
            }

            VersionMetadata.LibraryArtifact artifact = lib.downloads().artifact();
            Path target = libsDir.resolve(artifact.path());
            if (!alreadyCorrect(target, artifact.sha1())) {
                downloader.downloadVerified(URI.create(artifact.url()), artifact.sha1(), target);
            }
            allowed++;

            if (isNativeJar(lib.name(), artifact.path())) {
                nativeJarPaths.add(artifact.path());
            }
        }

        Files.writeString(manifest, String.join("\n", nativeJarPaths));
        getLogger().lifecycle("Resolved {} libraries for {} ({} native)", allowed, os.name(), nativeJarPaths.size());
    }

    private static boolean alreadyCorrect(Path target, String expectedSha1) throws IOException {
        if (!Files.exists(target)) {
            return false;
        }
        return MojangDownloader.sha1Hex(Files.readAllBytes(target)).equalsIgnoreCase(expectedSha1);
    }

    private static boolean isNativeJar(String name, String path) {
        // Modern MC: native libraries are split into separate library entries
        // named like "org.lwjgl:lwjgl-natives-linux:3.3.3" — the marker is
        // "-natives-" in the artifact id (not ":natives-" — the colon is
        // the group/artifact separator). The same fragment appears in the
        // Maven path under both the artifact-id directory and the jar
        // filename.
        if (name != null && name.contains("-natives-")) return true;
        return path != null && path.contains("-natives-");
    }
}
