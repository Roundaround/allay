package me.roundaround.allay.verify;

import me.roundaround.allay.game.PackVersion;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.Directory;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Asserts that every Minecraft-coupled value this build emitted matches
 * what the targeted Minecraft version's own metadata says.
 *
 * <p>Exists because Allay serves every supported Minecraft version from
 * one plugin build. That's the design, and it works — but it means a
 * value that quietly stopped varying doesn't announce itself at a fork
 * point. It stays wrong until someone builds an older branch. Running
 * this in a per-version CI matrix is what turns that silence into a
 * failure, and running it locally is what makes the matrix testable
 * without CI.
 *
 * @see DerivedVersionVerifier for the individual assertions
 */
public abstract class VerifyDerivedVersionsTask extends DefaultTask {

    public VerifyDerivedVersionsTask() {
        setDescription(
                "Verifies Minecraft-derived build outputs (pack format, manifest version ranges) "
                        + "against the targeted version's own metadata.");
    }

    /** {@code populateModResources}' output — the files Allay itself derived. */
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    @Optional
    public abstract DirectoryProperty getEmittedResourcesDir();

    /** The {@code pack_version} sidecar lifted out of the client JAR. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getPackVersionFile();

    @Input
    public abstract Property<String> getMinecraftVersion();

    @Input
    public abstract Property<String> getLoaderId();

    @Input
    public abstract Property<String> getModId();

    @Input
    public abstract Property<String> getModManifestPath();

    /**
     * Allay task names registered on this project, snapshotted in
     * {@code afterEvaluate}. Compared against
     * {@link #getRequiredTaskNames()} to catch a project that degraded to
     * java-library-only and would otherwise verify an empty build.
     */
    @Input
    public abstract SetProperty<String> getPresentTaskNames();

    @Input
    public abstract SetProperty<String> getRequiredTaskNames();

    @OutputFile
    public abstract RegularFileProperty getReportFile();

    @TaskAction
    public void verify() throws IOException {
        PackVersion packVersion = PackVersion.fromJson(
                Files.readString(getPackVersionFile().get().getAsFile().toPath()));
        File emitted = getEmittedResourcesDir().map(Directory::getAsFile).getOrNull();

        List<DerivedVersionCheck> checks = DerivedVersionVerifier.verify(
                new DerivedVersionVerifier.Inputs(
                        emitted == null || !emitted.isDirectory() ? null : emitted.toPath(),
                        packVersion,
                        getMinecraftVersion().get(),
                        getLoaderId().get(),
                        getModId().get(),
                        getModManifestPath().get(),
                        getPresentTaskNames().get(),
                        getRequiredTaskNames().get()));

        String report = render(checks);
        Path reportFile = getReportFile().get().getAsFile().toPath();
        Files.createDirectories(reportFile.getParent());
        Files.writeString(reportFile, report, StandardCharsets.UTF_8);

        List<DerivedVersionCheck> failures = checks.stream().filter(DerivedVersionCheck::failed).toList();
        if (failures.isEmpty()) {
            getLogger().lifecycle("{}", report);
            return;
        }

        StringBuilder message = new StringBuilder("Allay: ")
                .append(failures.size())
                .append(failures.size() == 1 ? " derived value does not match Minecraft "
                        : " derived values do not match Minecraft ")
                .append(getMinecraftVersion().get())
                .append(" (")
                .append(getLoaderId().get())
                .append(").\n");
        for (DerivedVersionCheck check : failures) {
            message.append("\n  ").append(check.name())
                    .append("\n    emitted:  ").append(check.emitted())
                    .append("\n    expected: ").append(check.expected())
                    .append("\n    ").append(check.detail()).append('\n');
        }
        message.append("\nFull report: ").append(reportFile);
        throw new GradleException(message.toString());
    }

    private String render(List<DerivedVersionCheck> checks) {
        List<String> lines = new ArrayList<>();
        lines.add("Allay derived-version verification");
        lines.add("  minecraft_version : " + getMinecraftVersion().get());
        lines.add("  loader            : " + getLoaderId().get());
        lines.add("  mod_id            : " + getModId().get());
        lines.add("");
        for (DerivedVersionCheck check : checks) {
            lines.add(String.format("  %-4s %s", check.status(), check.name()));
            if (check.emitted() != null) {
                lines.add("         emitted:  " + check.emitted());
            }
            if (check.expected() != null) {
                lines.add("         expected: " + check.expected());
            }
            if (check.detail() != null) {
                lines.add("         " + check.detail());
            }
        }
        return String.join("\n", lines) + "\n";
    }
}
