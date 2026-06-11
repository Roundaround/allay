package me.roundaround.allay.publish.modrinth;

import me.roundaround.allay.publish.ReleaseMetadata;
import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end coverage of the version title/slug/game-version composition
 * through the real task — the layer the functional tests can't reach in a
 * JDK-less sub-build environment.
 */
class PublishToModrinthTaskMetadataTest {

    @TempDir
    File tempDir;

    /** Newest-first manifest with a snapshot between point releases (dropped by expansion). */
    private static final String MANIFEST = """
            {
              "latest": {"release": "26.1.2", "snapshot": "26.2-pre-6"},
              "versions": [
                {"id": "26.1.2", "type": "release", "url": "", "sha1": ""},
                {"id": "26.1.2-rc-1", "type": "snapshot", "url": "", "sha1": ""},
                {"id": "26.1.1", "type": "release", "url": "", "sha1": ""},
                {"id": "26.1", "type": "release", "url": "", "sha1": ""}
              ]
            }
            """;

    @Test
    void rangeProducesTitleSlugAndExpandedGameVersions() throws IOException {
        Path manifest = tempDir.toPath().resolve("manifest.json");
        Files.writeString(manifest, MANIFEST);
        Path jar = tempDir.toPath().resolve("invisibleframes-fabric-2.0.1+26.1.jar");
        Files.writeString(jar, "x");
        Path changelog = tempDir.toPath().resolve("2.0.1.md");
        Files.writeString(changelog, "- Fixed the flicker\n- Added a toggle");

        Project project = ProjectBuilder.builder().withProjectDir(tempDir).build();
        PublishToModrinthTask task = project.getTasks().register("pub", PublishToModrinthTask.class).get();
        task.getModName().set("Invisible Frames");
        task.getModVersion().set("2.0.1");
        task.getMinecraftVersion().set("26.1");
        task.getLoaderId().set("fabric");
        task.getLoaderDisplayName().set("Fabric");
        task.getLoaders().set(List.of("fabric", "quilt"));
        task.getGameVersionsExplicit().set(List.of());
        task.getRangeStart().set("26.1");
        task.getRangeEnd().set("26.1.2");
        task.getVersionManifest().set(manifest.toFile());
        task.getVersionType().set("release");
        task.getPrimaryJar().set(jar.toFile());
        task.getChangelogFile().set(changelog.toFile());
        task.getBaseUrl().set("https://api.modrinth.com/v2");

        ReleaseMetadata md = task.buildMetadata();

        assertEquals("2.0.1 for 26.1-26.1.2 Fabric", md.displayName(),
                "title stays the active loader even when loaders[] lists more");
        assertEquals("2.0.1+26.1-fabric", md.versionNumber(),
                "slug stays the active loader (fabric), not quilt");
        assertEquals(List.of("26.1", "26.1.1", "26.1.2"), md.gameVersions(),
                "range expands to every in-window release");
        assertEquals(List.of("fabric", "quilt"), md.loaders(),
                "loaders[] advertises the extra-loader compatibility");
        assertEquals("- Fixed the flicker\n- Added a toggle", md.changelog(),
                "changelog file contents are read at task time");

        // --preview renders the same resolved values without a token/network.
        String preview = task.renderPreview(md);
        assertTrue(preview.contains("dry run"), "preview is labelled a dry run");
        assertTrue(preview.contains("2.0.1 for 26.1-26.1.2 Fabric"), "title");
        assertTrue(preview.contains("2.0.1+26.1-fabric"), "version number slug");
        assertTrue(preview.contains("26.1, 26.1.1, 26.1.2"), "expanded game versions");
        assertTrue(preview.contains("fabric, quilt"), "loaders");
        assertTrue(preview.contains("- Fixed the flicker"), "rendered changelog");
    }

    @Test
    void noRangeFallsBackToSingleMinecraftVersion() throws IOException {
        Path jar = tempDir.toPath().resolve("mymod-fabric-1.0.0+26.1.jar");
        Files.writeString(jar, "x");

        Project project = ProjectBuilder.builder().withProjectDir(tempDir).build();
        PublishToModrinthTask task = project.getTasks().register("pub", PublishToModrinthTask.class).get();
        task.getModName().set("My Mod");
        task.getModVersion().set("1.0.0");
        task.getMinecraftVersion().set("26.1");
        task.getLoaderId().set("neoforge");
        task.getLoaderDisplayName().set("NeoForge");
        task.getGameVersionsExplicit().set(List.of());
        task.getVersionType().set("release");
        task.getPrimaryJar().set(jar.toFile());
        task.getChangelogEntries().set(List.of("Initial release"));

        ReleaseMetadata md = task.buildMetadata();

        assertEquals("1.0.0 for 26.1 NeoForge", md.displayName(), "single MC → no dash, no manifest needed");
        assertEquals("1.0.0+26.1-neoforge", md.versionNumber());
        assertEquals(List.of("26.1"), md.gameVersions());
        assertEquals(List.of("neoforge"), md.loaders(), "unset loaders[] falls back to the active loader");
        assertEquals("- Initial release", md.changelog(), "inline entries render to bullets at task time");
    }
}
