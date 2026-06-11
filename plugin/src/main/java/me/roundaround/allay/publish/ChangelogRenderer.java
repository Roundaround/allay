package me.roundaround.allay.publish;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Renders a list of changelog entries as a markdown bulleted list — the
 * {@code release.changelog} inline alternative to {@code release.changelogFile}.
 * Pure, no I/O.
 */
public final class ChangelogRenderer {

    private ChangelogRenderer() {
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
}
