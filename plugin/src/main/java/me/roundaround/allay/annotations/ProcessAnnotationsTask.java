package me.roundaround.allay.annotations;

import com.google.gson.GsonBuilder;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Runs the {@link ClassFileScanner} over the project's compiled classes
 * (Phase 8a) and writes the resolved {@link ScanResult} as JSON for
 * {@code populateModResources} to consume (SPEC §5.6, §6).
 *
 * <p>Output path: {@code {buildDir}/allay/annotations/out.json}.
 *
 * <p>Game-JAR scanning (for mixin env auto-detection from
 * {@code @Environment}) and library-JAR scanning (for library mixins
 * folded into the consumer's manifest) are deferred — both extend the
 * same scanner via additional {@code scan(Path)} calls but need Phase 11
 * (library bundling) and a refinement pass to be useful, so they don't
 * land in this task yet.
 */
public abstract class ProcessAnnotationsTask extends DefaultTask {

    public ProcessAnnotationsTask() {
        setGroup("Allay");
        setDescription("Scans compiled classes for Allay's auto-registration annotations.");
    }

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getProjectClasses();

    @OutputFile
    public abstract RegularFileProperty getOutputFile();

    @TaskAction
    public void process() throws IOException {
        ClassFileScanner scanner = new ClassFileScanner();
        for (File classDir : getProjectClasses().getFiles()) {
            if (classDir.exists()) {
                scanner.scan(classDir.toPath());
            }
        }

        ScanResult result = scanner.build();

        Path output = getOutputFile().get().getAsFile().toPath();
        Files.createDirectories(output.getParent());
        String json = new GsonBuilder().setPrettyPrinting().create().toJson(result);
        Files.writeString(output, json);

        getLogger().lifecycle("Annotations: {} entrypoints, {} mixins, {} injected interfaces",
                result.entrypoints().values().stream().mapToInt(java.util.List::size).sum(),
                result.mixins().size(),
                result.injectedInterfaces().size());
    }
}
