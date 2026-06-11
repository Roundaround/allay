package me.roundaround.allay.publish;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublishPreviewTest {

    @Test
    void renderBoxesAndAlignsRows() {
        String out = PublishPreview.render("Header", List.of(
                new PublishPreview.Row("A", "one"),
                new PublishPreview.Row("Bcd", "two")));
        assertTrue(out.contains("┌─ Header "), "top rule carries the header");
        assertTrue(out.contains("└─"), "bottom rule");
        // Labels are padded to a common width, so the values line up.
        int aValueCol = out.indexOf("one") - out.indexOf("│ A");
        int bValueCol = out.indexOf("two") - out.indexOf("│ Bcd");
        assertEquals(aValueCol, bValueCol, "values share a column regardless of label length");
    }

    @Test
    void multiLineValueIndentsContinuationUnderTheValueColumn() {
        String out = PublishPreview.render("H", List.of(
                new PublishPreview.Row("Changelog", "- a\n- b")));
        String[] lines = out.split("\n");
        String continuation = java.util.Arrays.stream(lines)
                .filter(l -> l.contains("- b")).findFirst().orElseThrow();
        assertFalse(continuation.contains("Changelog"), "continuation line omits the label");
        assertTrue(continuation.startsWith("│ "), "continuation still inside the box");
    }

    @Test
    void depsListsNonEmptyBucketsOnly() {
        assertEquals("required: fabric-api\noptional: modmenu",
                PublishPreview.deps(Map.of("required", List.of("fabric-api"), "optional", List.of("modmenu"))));
        assertEquals("(none)", PublishPreview.deps(Map.of()));
    }

    @Test
    void filesListsAttachmentsWithRole() {
        ReleaseMetadata md = new ReleaseMetadata("n", "v", List.of(), List.of(), "release", "",
                List.of(new ReleaseMetadata.Attachment(Path.of("/tmp/mymod-1.0.jar"), "primary"),
                        new ReleaseMetadata.Attachment(Path.of("/tmp/mymod-1.0-sources.jar"), "sources")));
        String files = PublishPreview.files(md);
        assertTrue(files.contains("mymod-1.0.jar   (primary)"));
        assertTrue(files.contains("mymod-1.0-sources.jar   (sources)"));
    }

    @Test
    void orNoneFallsBackForBlank() {
        assertEquals("(none)", PublishPreview.orNone(""));
        assertEquals("(none)", PublishPreview.orNone("  "));
        assertEquals("(none)", PublishPreview.orNone(null));
        assertEquals("kept", PublishPreview.orNone("kept"));
    }
}
