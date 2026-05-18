package me.roundaround.allay.library;

import me.roundaround.allay.dsl.BundledLibraryArtifact;
import org.gradle.api.Project;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GenerateBundleInfoTaskTest {

    @TempDir
    File tempDir;

    private GenerateBundleInfoTask task;

    @BeforeEach
    void setUp() {
        Project project = ProjectBuilder.builder().build();
        TaskProvider<GenerateBundleInfoTask> provider =
                project.getTasks().register("generateBundleInfo", GenerateBundleInfoTask.class);
        task = provider.get();
        assertNotNull(task);
    }

    @Test
    void writesClassUnderEachLibraryNamespace() throws IOException {
        seedConsumerIdentity();
        task.getLibraryArtifacts().set(Set.of(stubArtifact("me.roundaround", "samplelib")));

        task.generate();

        Path expected = tempDir.toPath()
                .resolve("me/roundaround/samplelib/gen/BundleInfo.java");
        assertTrue(Files.exists(expected),
                "BundleInfo source written under the LIBRARY's namespace, not the consumer's. "
                        + "(The Shadow JAR step relocates it to the consumer namespace at JAR time.)");
    }

    @Test
    void emittedSourceContainsConsumerIdentityFields() throws IOException {
        seedConsumerIdentity();
        task.getLibraryArtifacts().set(Set.of(stubArtifact("me.roundaround", "samplelib")));

        task.generate();

        String source = Files.readString(tempDir.toPath()
                .resolve("me/roundaround/samplelib/gen/BundleInfo.java"));
        assertTrue(source.contains("package me.roundaround.samplelib.gen;"),
                "package declaration matches library namespace: " + source);
        assertTrue(source.contains("public final class BundleInfo {"),
                "class is final: " + source);
        assertTrue(source.contains("public static final String GROUP_ID = \"com.example\";"),
                "GROUP_ID emitted: " + source);
        assertTrue(source.contains("public static final String MOD_ID = \"testmod\";"),
                "MOD_ID emitted: " + source);
        assertTrue(source.contains("public static final String VERSION = \"0.1.0\";"),
                "VERSION emitted: " + source);
        assertTrue(source.contains("public static final String MINECRAFT_VERSION = \"26.1\";"),
                "MINECRAFT_VERSION emitted: " + source);
        assertTrue(source.contains("public static final String FULL_VERSION = \"0.1.0+26.1\";"),
                "FULL_VERSION emitted: " + source);
        assertTrue(source.contains("private BundleInfo() {}"),
                "Private no-arg constructor: " + source);
        assertTrue(source.contains("@SuppressWarnings(\"unused\")"),
                "@SuppressWarnings to suppress noise from fields the consumer doesn't read directly: " + source);
        assertTrue(source.contains("@NotNull"),
                "@NotNull annotations on String fields: " + source);
    }

    @Test
    void emitsOneBundleInfoPerLibrary() throws IOException {
        // Multi-library: two libraries from different groups + one
        // multi-module library (trove-fabric-core / trove-fabric-gui both
        // collapse to ONE identity per the first-dash-segment rule, so
        // only one BundleInfo emerges for it).
        seedConsumerIdentity();
        task.getLibraryArtifacts().set(Set.of(
                stubArtifact("com.example", "somelib"),
                stubArtifact("me.roundaround", "trove-fabric-core"),
                stubArtifact("me.roundaround", "trove-fabric-gui")));

        task.generate();

        Path somelib = tempDir.toPath().resolve("com/example/somelib/gen/BundleInfo.java");
        Path trove = tempDir.toPath().resolve("me/roundaround/trove/gen/BundleInfo.java");
        assertTrue(Files.exists(somelib), "first library's BundleInfo: " + somelib);
        assertTrue(Files.exists(trove), "trove identity collapses across modules: " + trove);
    }

    @Test
    void emptyArtifactSetWritesNothing() throws IOException {
        seedConsumerIdentity();
        task.getLibraryArtifacts().set(Set.of());

        task.generate();

        try (var stream = Files.list(tempDir.toPath())) {
            assertTrue(stream.findAny().isEmpty(),
                    "No BundleInfo files emitted when libBundle has no artifacts");
        }
    }

    @Test
    void escapesSpecialCharactersInStringLiterals() throws IOException {
        seedConsumerIdentity();
        task.getModVersion().set("0.1.0\"with\\escapes");
        task.getLibraryArtifacts().set(Set.of(stubArtifact("me.roundaround", "samplelib")));

        task.generate();

        String source = Files.readString(tempDir.toPath()
                .resolve("me/roundaround/samplelib/gen/BundleInfo.java"));
        assertTrue(source.contains("VERSION = \"0.1.0\\\"with\\\\escapes\";"),
                "Quote and backslash escaped in string literal: " + source);
    }

    @Test
    void rerunOverwritesExistingFile() throws IOException {
        seedConsumerIdentity();
        task.getLibraryArtifacts().set(Set.of(stubArtifact("me.roundaround", "samplelib")));

        task.generate();
        task.getModId().set("renamed");
        task.generate();

        String source = Files.readString(tempDir.toPath()
                .resolve("me/roundaround/samplelib/gen/BundleInfo.java"));
        assertTrue(source.contains("MOD_ID = \"renamed\""),
                "Second run overwrote the file: " + source);
    }

    private void seedConsumerIdentity() {
        task.getGroupId().set("com.example");
        task.getModId().set("testmod");
        task.getModVersion().set("0.1.0");
        task.getMinecraftVersion().set("26.1");
        task.getFullVersion().set("0.1.0+26.1");
        task.getOutputDirectory().set(tempDir);
    }

    private static BundledLibraryArtifact stubArtifact(String group, String artifactId) {
        return new BundledLibraryArtifact(group, artifactId, null);
    }
}
