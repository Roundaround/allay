package me.roundaround.allay.sources;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.tasks.OutputFiles;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Places the decompiled game sources jar next to the runtime game jars as
 * {@code <jar>-sources.jar}. IntelliJ's Gradle importer attaches sources to a
 * plain file dependency only from that sibling, and the raw jar rides the
 * runtime classpath as a file dependency — so without this, tooling that
 * resolves a game class through the runtime library (the Minecraft Dev plugin's
 * {@code @Mixin} navigation, for one) lands on bytecode even though the
 * compile-side {@code patched-client} coordinate carries sources.
 *
 * <p>Hard-links when the cache filesystem allows it, copies otherwise.
 */
public abstract class LinkRuntimeSourcesTask extends DefaultTask {
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getSourcesJar();

    @OutputFiles
    public abstract ConfigurableFileCollection getSiblingSourcesJars();

    @TaskAction
    public void link() throws IOException {
        Path source = getSourcesJar().get().getAsFile().toPath();
        for (File sibling : getSiblingSourcesJars().getFiles()) {
            Path target = sibling.toPath();
            Files.createDirectories(target.getParent());
            Files.deleteIfExists(target);
            try {
                Files.createLink(target, source);
            } catch (IOException | UnsupportedOperationException e) {
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
}
