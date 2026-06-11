package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ReleaseExtensionTest {

    private final Project project = ProjectBuilder.builder().build();

    private ReleaseExtension newExtension() {
        return project.getObjects().newInstance(ReleaseExtension.class);
    }

    @Test
    void allPropertiesAreUnsetByDefault() {
        ReleaseExtension ext = newExtension();
        assertFalse(ext.getDescriptionFile().isPresent());
        assertFalse(ext.getChangelogFile().isPresent());
        assertFalse(ext.getChangelogDir().isPresent());
        assertFalse(ext.getChangelog().isPresent() && !ext.getChangelog().get().isEmpty());
        assertFalse(ext.getVersionType().isPresent());
        assertFalse(ext.getGameVersions().isPresent() && !ext.getGameVersions().get().isEmpty());
        assertFalse(ext.getMinecraftVersionRangeStart().isPresent());
        assertFalse(ext.getMinecraftVersionRangeEnd().isPresent());
        assertFalse(ext.getLoaders().isPresent() && !ext.getLoaders().get().isEmpty());
        assertFalse(ext.getEnvironments().isPresent() && !ext.getEnvironments().get().isEmpty());
        assertFalse(ext.getSourcesJar().isPresent());
    }

    @Test
    void propertiesAcceptValuesViaPropertySetters() {
        ReleaseExtension ext = newExtension();
        ext.getVersionType().set("beta");
        ext.getSourcesJar().set(true);
        ext.getGameVersions().set(List.of("26.1", "26.1.1"));
        ext.minecraftVersions("26.1", "26.1.2");
        ext.getLoaders().set(List.of("fabric", "quilt"));
        ext.getEnvironments().set(List.of("client", "server"));
        ext.changelog("Fixed X", "Added Y");

        File readme = new File("/tmp/allay-test-readme.md").getAbsoluteFile();
        File changelog = new File("/tmp/allay-test-changelog.md").getAbsoluteFile();
        ext.getDescriptionFile().set(readme);
        ext.getChangelogFile().set(changelog);
        File changelogDir = new File("/tmp/allay-test-changelogs").getAbsoluteFile();
        ext.getChangelogDir().set(changelogDir);

        assertEquals("beta", ext.getVersionType().get());
        assertEquals(true, ext.getSourcesJar().get());
        assertEquals(List.of("26.1", "26.1.1"), ext.getGameVersions().get());
        assertEquals("26.1", ext.getMinecraftVersionRangeStart().get());
        assertEquals("26.1.2", ext.getMinecraftVersionRangeEnd().get());
        assertEquals(List.of("fabric", "quilt"), ext.getLoaders().get());
        assertEquals(List.of("client", "server"), ext.getEnvironments().get());
        assertEquals(List.of("Fixed X", "Added Y"), ext.getChangelog().get(),
                "changelog(...) varargs sets the entry list");
        // RegularFileProperty resolves relative paths against the project root,
        // so this assertion only holds when the source File is already absolute.
        assertEquals(readme, ext.getDescriptionFile().getAsFile().get());
        assertEquals(changelog, ext.getChangelogFile().getAsFile().get());
        assertEquals(changelogDir, ext.getChangelogDir().getAsFile().get());
    }
}
