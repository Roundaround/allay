package me.roundaround.allay.publish;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChangelogRendererTest {

    @Test
    void rendersEntriesAsMarkdownBullets() {
        assertEquals("- Fixed X\n- Added Y\n- Improved Z",
                ChangelogRenderer.toBulletedMarkdown(List.of("Fixed X", "Added Y", "Improved Z")));
    }

    @Test
    void singleEntryHasNoTrailingNewline() {
        assertEquals("- Only one", ChangelogRenderer.toBulletedMarkdown(List.of("Only one")));
    }

    @Test
    void blankAndNullEntriesAreDropped() {
        assertEquals("- a\n- b",
                ChangelogRenderer.toBulletedMarkdown(Arrays.asList("a", "  ", "", null, "b")));
    }

    @Test
    void entriesAreStripped() {
        assertEquals("- trimmed", ChangelogRenderer.toBulletedMarkdown(List.of("  trimmed  ")));
    }

    @Test
    void emptyOrNullListRendersEmpty() {
        assertEquals("", ChangelogRenderer.toBulletedMarkdown(List.of()));
        assertEquals("", ChangelogRenderer.toBulletedMarkdown(null));
    }
}
