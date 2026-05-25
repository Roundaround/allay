package me.roundaround.allay.bootstrap;

import me.roundaround.allay.AllayTaskGroups;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Scaffolds the per-loader subproject directories of a multi-loader mod
 * build (TASKS.md "Loader matrix" — multi-loader mods are multi-subproject
 * Gradle builds with one Allay subproject per loader). For each of
 * {@code fabric/}, {@code neoforge/}, {@code forge/} that doesn't already
 * exist under {@link #getParentDirectory()}, writes a minimal
 * {@code build.gradle.kts} applying Allay and a {@code gradle.properties}
 * setting {@code loader=<id>}; existing dirs are left alone so the task
 * is safe to re-run.
 *
 * <p>The umbrella project is expected to carry the shared mod identity
 * properties ({@code mod_id}, {@code mod_version}, {@code minecraft_version},
 * {@code loader_version}) in its own {@code gradle.properties} — Gradle
 * propagates root properties down to subprojects, so each per-loader
 * {@code gradle.properties} only sets {@code loader}.
 *
 * <p>Mutating {@code settings.gradle.kts} is intentionally NOT part of
 * the task — the file's shape varies and a botched include block is worse
 * than printing a hint at the end and letting the developer paste it in.
 */
@DisableCachingByDefault(because = "Bootstrapping action; no caching contract.")
public abstract class BootstrapLoaderSubprojectsTask extends DefaultTask {

    private static final List<String> LOADERS = List.of("fabric", "neoforge", "forge");

    public BootstrapLoaderSubprojectsTask() {
        setGroup(AllayTaskGroups.SETUP);
        setDescription("Scaffold subproject dirs (fabric/, neoforge/, forge/) for a multi-loader mod build.");
    }

    /**
     * Parent directory the per-loader subprojects are created under.
     * Defaults to the project directory of the project this task is
     * registered on (typically the umbrella root project of a multi-loader
     * build).
     */
    @Internal
    public abstract DirectoryProperty getParentDirectory();

    @TaskAction
    public void bootstrap() throws IOException {
        Path parent = getParentDirectory().get().getAsFile().toPath();
        Files.createDirectories(parent);

        List<String> created = new ArrayList<>();
        List<String> skipped = new ArrayList<>();

        for (String loader : LOADERS) {
            Path dir = parent.resolve(loader);
            if (Files.exists(dir)) {
                getLogger().lifecycle("Skipping {} — already exists at {}", loader, dir);
                skipped.add(loader);
                continue;
            }

            Files.createDirectories(dir.resolve("src/main/java"));
            Files.createDirectories(dir.resolve("src/main/resources"));

            // .gitkeep so the empty source dirs survive `git add` — otherwise
            // they'd vanish on commit and the consumer would need to re-mkdir
            // before importing into an IDE.
            Files.writeString(dir.resolve("src/main/java/.gitkeep"), "", StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("src/main/resources/.gitkeep"), "", StandardCharsets.UTF_8);

            Files.writeString(dir.resolve("build.gradle.kts"), """
                    plugins {
                        id("me.roundaround.allay")
                    }
                    """, StandardCharsets.UTF_8);

            // Only `loader` here — the umbrella's gradle.properties is expected
            // to carry the shared mod identity (mod_id, mod_version,
            // minecraft_version, loader_version), and Gradle inherits root
            // props into every subproject.
            Files.writeString(dir.resolve("gradle.properties"),
                    "loader=" + loader + "\n", StandardCharsets.UTF_8);

            getLogger().lifecycle("Created {}/", dir);
            created.add(loader);
        }

        if (created.isEmpty() && skipped.size() == LOADERS.size()) {
            getLogger().lifecycle("All loader subprojects already exist; nothing to do.");
            return;
        }
        if (!created.isEmpty()) {
            String includeArgs = created.stream()
                    .map(s -> "\"" + s + "\"")
                    .collect(Collectors.joining(", "));
            getLogger().lifecycle(
                    "Add `include({})` to your settings.gradle.kts to register the new subprojects.",
                    includeArgs);
        }
    }
}
