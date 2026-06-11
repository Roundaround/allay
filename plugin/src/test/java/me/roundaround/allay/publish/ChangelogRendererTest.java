package me.roundaround.allay.publish;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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

    // ---- resolveFile (config time): which file ----

    @Test
    void resolveFileExplicitWinsOverDir() throws IOException {
        File file = write("explicit.md", "from file");
        File dir = versionDir("2.0.1.md", "from dir");
        assertEquals(file, ChangelogRenderer.resolveFile(file, dir, "2.0.1"));
    }

    @Test
    void resolveFileMatchesVersionedDirFile() throws IOException {
        File dir = versionDir("2.0.1.md", "anything");
        assertEquals(new File(dir, "2.0.1.md"), ChangelogRenderer.resolveFile(null, dir, "2.0.1"));
    }

    @Test
    void resolveFileMatchesByVersionNotOtherFiles() throws IOException {
        File dir = new File(tempDir, "changelogs");
        dir.mkdirs();
        Files.writeString(new File(dir, "2.0.0.md").toPath(), "old");
        Files.writeString(new File(dir, "2.0.1.md").toPath(), "current");
        assertEquals("2.0.1.md", ChangelogRenderer.resolveFile(null, dir, "2.0.1").getName());
    }

    @Test
    void resolveFileNullWhenNoSource() {
        assertNull(ChangelogRenderer.resolveFile(null, null, "2.0.1"));
    }

    @Test
    void resolveFileNullWhenVersionMissing() throws IOException {
        File dir = versionDir("2.0.0.md", "old");
        assertNull(ChangelogRenderer.resolveFile(null, dir, "9.9.9"));
    }

    // ---- render (task time): inline entries vs file contents ----

    @Test
    void renderInlineEntriesWinOverFile() throws IOException {
        File file = write("cl.md", "from file");
        assertEquals("- inline", ChangelogRenderer.render(List.of("inline"), file));
    }

    @Test
    void renderReadsFileContentsWhenNoEntries() throws IOException {
        File file = write("cl.md", "- Fixed the crash\n- Added a setting");
        assertEquals("- Fixed the crash\n- Added a setting",
                ChangelogRenderer.render(List.of(), file));
    }

    @Test
    void renderEmptyWhenNoEntriesAndNoFile() {
        assertEquals("", ChangelogRenderer.render(List.of(), null));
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
