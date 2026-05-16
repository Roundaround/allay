package me.roundaround.allay.runs;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Surface implemented by each per-IDE run-config emitter
 * ({@link IntelliJRunConfigWriter}, {@link EclipseRunConfigWriter},
 * {@link VsCodeRunConfigWriter}). All three sit behind the same
 * {@code generateRunConfigs} task (SPEC §5.16); the writer's
 * {@link #isApplicable(File)} returns whether this IDE's marker file
 * exists ({@code .idea/}, {@code .project}, {@code .vscode/}) and
 * {@link #write(File, RunConfigSpec, ResolvedTokens)} renders one config.
 *
 * <h2>Merge policy: marker-based</h2>
 *
 * The first time Allay generates an IDE file it tags the file with an
 * {@value #MARKER} marker. On re-runs:
 * <ul>
 *   <li>If the file does not exist → write a new one.</li>
 *   <li>If the file exists AND carries the marker → overwrite (Allay
 *       still owns it).</li>
 *   <li>If the file exists AND does NOT carry the marker → leave alone
 *       (the user has hand-edited; respect that).</li>
 * </ul>
 *
 * <p>This lets Allay propagate updated JVM args / env vars / main classes
 * to fresh checkouts and managed configs while still respecting the
 * standard "drop the Allay marker comment if you want to take ownership"
 * escape hatch.
 */
public interface IdeRunConfigWriter {

    /** XML-comment marker used by the IntelliJ + Eclipse writers. */
    String MARKER = "allay:managed";

    /** JSON field name used by the VS Code writer. */
    String JSON_MARKER_FIELD = "_allay";

    /** JSON field value paired with {@link #JSON_MARKER_FIELD}. */
    String JSON_MARKER_VALUE = "managed";

    /**
     * Resolved token values for one materialization of a run-config spec.
     * Created once per {@code generateRunConfigs} invocation and reused
     * across every spec / writer.
     */
    record ResolvedTokens(
            List<String> programArgs,
            List<String> jvmArgs,
            Map<String, String> envVars
    ) {}

    /**
     * {@code true} if this IDE's marker exists under {@code rootProjectDir}.
     * IntelliJ: {@code .idea/} directory; Eclipse: {@code .project} file
     * in the project's own directory (Buildship convention); VS Code:
     * {@code .vscode/} directory.
     */
    boolean isApplicable(File rootProjectDir, File projectDir);

    /**
     * Render the spec into this IDE's file format. Implementations are
     * responsible for the marker check + merge policy; see the interface
     * javadoc.
     */
    void write(
            File rootProjectDir,
            File projectDir,
            RunConfigSpec spec,
            ResolvedTokens tokens) throws IOException;

    /**
     * The path the writer would produce for the given spec, used by the
     * task to declare {@link org.gradle.api.tasks.OutputFiles}. Implementations
     * return {@code null} when {@link #isApplicable} is {@code false}, so
     * callers can quietly skip un-applicable IDEs.
     */
    Path outputFor(File rootProjectDir, File projectDir, RunConfigSpec spec);

    /**
     * Filename-safe rendering of an arbitrary display name. Strips every
     * char outside {@code [a-zA-Z0-9_$-]} (mirrors Loom's
     * {@code RunConfig#configName.replaceAll("[^a-zA-Z0-9$_]", "_")} but
     * also keeps {@code -} so {@code clientWithDevLogin} survives intact
     * if the maintainer ever switches to dashes).
     */
    static String sanitizeFileName(String name) {
        return name.replaceAll("[^a-zA-Z0-9$_\\-]", "_");
    }

    /**
     * Read a small text file fully — short enough that one
     * {@link Files#readString} call is fine.
     */
    static String readFileSafe(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    /** Write a string to a path, creating parent dirs as needed. */
    static void writeFile(Path file, String contents) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, contents, StandardCharsets.UTF_8);
    }
}
