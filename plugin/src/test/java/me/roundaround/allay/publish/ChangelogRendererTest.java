package me.roundaround.allay.publish;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChangelogRendererTest {

    @TempDir
    File tempDir;

    // ---- toBulletedMarkdown ----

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

    // ---- resolve precedence ----

    @Test
    void resolvePrefersInlineEntries() throws IOException {
        File file = write("explicit.md", "from file");
        File dir = versionDir("2.0.1.md", "from dir");
        assertEquals("- inline",
                ChangelogRenderer.resolve(List.of("inline"), file, dir, "2.0.1"));
    }

    @Test
    void resolveFallsBackToExplicitFile() throws IOException {
        File file = write("explicit.md", "from file");
        File dir = versionDir("2.0.1.md", "from dir");
        assertEquals("from file",
                ChangelogRenderer.resolve(List.of(), file, dir, "2.0.1"),
                "explicit changelogFile beats the versioned dir");
    }

    @Test
    void resolveFallsBackToVersionedDirFile() throws IOException {
        File dir = versionDir("2.0.1.md", "- Fixed the crash\n- Added a setting");
        assertEquals("- Fixed the crash\n- Added a setting",
                ChangelogRenderer.resolve(List.of(), null, dir, "2.0.1"));
    }

    @Test
    void resolveMatchesByVersionNotOtherFiles() throws IOException {
        File dir = new File(tempDir, "changelogs");
        dir.mkdirs();
        Files.writeString(new File(dir, "2.0.0.md").toPath(), "old");
        Files.writeString(new File(dir, "2.0.1.md").toPath(), "current");
        assertEquals("current", ChangelogRenderer.resolve(List.of(), null, dir, "2.0.1"));
    }

    @Test
    void resolveEmptyWhenNoSource() {
        assertEquals("", ChangelogRenderer.resolve(List.of(), null, null, "2.0.1"));
    }

    @Test
    void resolveEmptyWhenVersionFileMissing() throws IOException {
        File dir = versionDir("2.0.0.md", "old");
        assertEquals("", ChangelogRenderer.resolve(List.of(), null, dir, "9.9.9"));
    }

    // ---- matchVersionFile extension candidates ----

    @Test
    void matchPrefersMarkdownOverTxt() throws IOException {
        File dir = new File(tempDir, "cl");
        dir.mkdirs();
        Files.writeString(new File(dir, "1.0.0.txt").toPath(), "txt");
        Files.writeString(new File(dir, "1.0.0.md").toPath(), "md");
        assertEquals("1.0.0.md", ChangelogRenderer.matchVersionFile(dir, "1.0.0").getName());
    }

    @Test
    void matchFallsBackToTxtThenNoExtension() throws IOException {
        File txtDir = new File(tempDir, "txt");
        txtDir.mkdirs();
        Files.writeString(new File(txtDir, "1.0.0.txt").toPath(), "txt");
        assertEquals("1.0.0.txt", ChangelogRenderer.matchVersionFile(txtDir, "1.0.0").getName());

        File bareDir = new File(tempDir, "bare");
        bareDir.mkdirs();
        Files.writeString(new File(bareDir, "1.0.0").toPath(), "bare");
        assertEquals("1.0.0", ChangelogRenderer.matchVersionFile(bareDir, "1.0.0").getName());
    }

    private File write(String name, String content) throws IOException {
        File f = new File(tempDir, name);
        Files.writeString(f.toPath(), content);
        return f;
    }

    private File versionDir(String fileName, String content) throws IOException {
        File dir = new File(tempDir, "changelogs-" + fileName);
        dir.mkdirs();
        Files.writeString(new File(dir, fileName).toPath(), content);
        return dir;
    }
}
