package me.roundaround.allay.publish;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Resolves the final changelog markdown for a release from its three
 * sources and renders inline entries as a bulleted list.
 */
public final class ChangelogRenderer {

    /** Filename extensions tried (in order) when matching {@code {dir}/{version}.{ext}}. */
    private static final List<String> CANDIDATE_EXTENSIONS = List.of(".md", ".markdown", ".txt", "");

    private ChangelogRenderer() {
    }

    /**
     * Resolve the changelog markdown, most-specific source first:
     * inline {@code entries} (rendered to bullets) → explicit
     * {@code changelogFile} → {@code changelogDir/{version}.{ext}} → empty.
     *
     * @param entries       {@code release.changelog} inline entries (may be empty)
     * @param explicitFile  {@code release.changelogFile}, or {@code null}
     * @param changelogDir  {@code release.changelogDir}, or {@code null}
     * @param version       the version key used to match a file in {@code changelogDir}
     */
    public static String resolve(List<String> entries, File explicitFile, File changelogDir, String version) {
        String rendered = toBulletedMarkdown(entries);
        if (!rendered.isEmpty()) {
            return rendered;
        }
        if (explicitFile != null && explicitFile.isFile()) {
            return readOrEmpty(explicitFile);
        }
        File matched = matchVersionFile(changelogDir, version);
        return matched != null ? readOrEmpty(matched) : "";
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
