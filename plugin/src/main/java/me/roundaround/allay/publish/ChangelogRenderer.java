package me.roundaround.allay.publish;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Changelog resolution split across the two phases so file <em>contents</em>
 * are read at task execution (a tracked {@code @InputFile}), not baked in at
 * configuration time:
 *
 * <ul>
 *   <li>{@link #resolveFile} (config time) — picks <em>which</em> file to
 *       read: the explicit {@code changelogFile}, else the version-matched
 *       {@code changelogDir/{version}.{ext}}.</li>
 *   <li>{@link #render} (task time) — turns the inline entries / resolved
 *       file into the final markdown, reading the file fresh each run.</li>
 * </ul>
 */
public final class ChangelogRenderer {

    /** Filename extensions tried (in order) when matching {@code {dir}/{version}.{ext}}. */
    private static final List<String> CANDIDATE_EXTENSIONS = List.of(".md", ".markdown", ".txt", "");

    private ChangelogRenderer() {
    }

    /**
     * Config-time: the changelog file to read — explicit {@code changelogFile}
     * wins, else the version-matched file in {@code changelogDir}, else
     * {@code null} (inline entries / no changelog).
     */
    public static File resolveFile(File explicitFile, File changelogDir, String version) {
        if (explicitFile != null && explicitFile.isFile()) {
            return explicitFile;
        }
        return matchVersionFile(changelogDir, version);
    }

    /**
     * Task-time: inline {@code entries} (rendered to bullets) win, else the
     * resolved file's contents (read fresh), else {@code ""}.
     */
    public static String render(List<String> entries, File fileOrNull) {
        String rendered = toBulletedMarkdown(entries);
        if (!rendered.isEmpty()) {
            return rendered;
        }
        return (fileOrNull != null && fileOrNull.isFile()) ? readOrEmpty(fileOrNull) : "";
    }

    /** Each non-blank entry → a {@code "- {entry}"} line. Null/empty/all-blank → {@code ""}. */
    public static String toBulletedMarkdown(List<String> entries) {
        if (entries == null) {
            return "";
        }
        return entries.stream()
                .filter(e -> e != null && !e.isBlank())
                .map(e -> "- " + e.strip())
                .collect(Collectors.joining("\n"));
    }

    /** {@code {dir}/{version}.{ext}} for the first existing ext, else {@code null}. */
    static File matchVersionFile(File dir, String version) {
        if (dir == null || version == null || !dir.isDirectory()) {
            return null;
        }
        for (String ext : CANDIDATE_EXTENSIONS) {
            File candidate = new File(dir, version + ext);
            if (candidate.isFile()) {
                return candidate;
            }
        }
        return null;
    }

    private static String readOrEmpty(File file) {
        try {
            return Files.readString(file.toPath());
        } catch (IOException e) {
            // Best-effort — empty changelog is the default.
            return "";
        }
    }
}
