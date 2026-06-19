package me.roundaround.allay.annotations;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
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
import java.util.List;

/**
 * Scans the {@code gametest} source set's compiled output for Allay's
 * {@code @ClientGameTest} / {@code @ServerGameTest} markers (plus the
 * {@code @Only} / {@code @Disabled} focus/skip markers) and writes the
 * discovered FQN lists to a small JSON ({@code build/allay/gametest/tests.json}).
 *
 * <p>Deliberately a SEPARATE pass from the manifest-driving {@code processAnnotations}:
 * folding the gametest classes into that task would create a configuration cycle
 * ({@code processAnnotations} → {@code populateModResources} → main {@code classes}
 * → {@code compileGametestJava} → {@code processAnnotations}) and would risk
 * leaking gametest-source mixins/entrypoints into the shipped manifest. This task
 * touches only the gametest output and feeds only the two game-test run tasks, so
 * it stays cleanly off the main pipeline.
 */
public abstract class ScanGameTestsTask extends DefaultTask {

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getGameTestClasses();

    @OutputFile
    public abstract RegularFileProperty getOutputFile();

    @TaskAction
    public void scan() throws IOException {
        ClassFileScanner scanner = new ClassFileScanner();
        for (File classDir : getGameTestClasses().getFiles()) {
            if (classDir.exists()) {
                scanner.scan(classDir.toPath());
            }
        }
        ScanResult result = scanner.build();

        JsonObject out = new JsonObject();
        out.add("clientGameTests", toArray(result.clientGameTests()));
        out.add("serverGameTests", toArray(result.serverGameTests()));
        out.add("integrationGameTests", toArray(result.integrationGameTests()));
        // @Only / @Disabled focus/skip markers — side-agnostic subsets that
        // GameTestConfigurator cross-references against the per-side lists when
        // it resolves which tests to actually launch.
        out.add("onlyGameTests", toArray(result.onlyGameTests()));
        out.add("disabledGameTests", toArray(result.disabledGameTests()));

        File output = getOutputFile().get().getAsFile();
        Files.createDirectories(output.toPath().getParent());
        Files.writeString(output.toPath(), new GsonBuilder().setPrettyPrinting().create().toJson(out));

        getLogger().lifecycle("Game tests: {} client, {} server, {} integration ({} @Only, {} @Disabled)",
                result.clientGameTests().size(), result.serverGameTests().size(),
                result.integrationGameTests().size(),
                result.onlyGameTests().size(), result.disabledGameTests().size());
    }

    private static JsonArray toArray(List<String> values) {
        JsonArray array = new JsonArray();
        for (String value : values) {
            array.add(value);
        }
        return array;
    }
}
