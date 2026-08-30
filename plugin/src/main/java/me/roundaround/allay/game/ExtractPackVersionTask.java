package me.roundaround.allay.game;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Extracts the client JAR's {@code pack_version} block into a small
 * sidecar next to the JAR, so downstream resource tasks can declare the
 * pack format as a task input without taking a ~250 MB JAR as an
 * {@code @InputFile}.
 *
 * <p>The indirection is deliberate. {@code populateModResources} needs
 * four integers; fingerprinting the whole client JAR for them would make
 * every resource re-process whenever the JAR is re-downloaded, and would
 * put a quarter-gigabyte hash on the up-to-date check of a task that
 * writes a handful of text files. The sidecar is a couple of hundred
 * bytes and only changes when the numbers do.
 *
 * <p>Written into the shared per-Gradle-user-home game cache alongside
 * {@code client.jar}, so every Allay project on the machine targeting
 * this MC version reuses one extraction.
 */
public abstract class ExtractPackVersionTask extends DefaultTask {

    public ExtractPackVersionTask() {
        setDescription(
                "Extracts pack_version (resource/data pack formats) from the client JAR's version.json.");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getClientJarFile();

    @OutputFile
    public abstract RegularFileProperty getOutputFile();

    @TaskAction
    public void extract() throws IOException {
        Path clientJar = getClientJarFile().get().getAsFile().toPath();
        String json = readVersionJson(clientJar);
        PackVersion packVersion = PackVersion.fromVersionJson(json, clientJar.toString());

        Path output = getOutputFile().get().getAsFile().toPath();
        Files.createDirectories(output.getParent());
        Files.writeString(output, packVersion.toJson(), StandardCharsets.UTF_8);

        getLogger().info(
                "Pack formats for {}: resource {}.{}, data {}.{}",
                clientJar.getParent().getFileName(),
                packVersion.resourceMajor(), packVersion.resourceMinor(),
                packVersion.dataMajor(), packVersion.dataMinor());
    }

    private static String readVersionJson(Path clientJar) throws IOException {
        try (ZipFile zip = new ZipFile(clientJar.toFile())) {
            ZipEntry entry = zip.getEntry(PackVersion.VERSION_JSON_ENTRY);
            if (entry == null) {
                throw new GradleException(
                        "Allay: " + clientJar + " has no " + PackVersion.VERSION_JSON_ENTRY
                                + " entry. Every Minecraft client JAR carries one, so this JAR is"
                                + " likely truncated — run `./gradlew cleanGameArtifacts` and"
                                + " build again.");
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }
}
