package me.roundaround.allay.library;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    void writesClassUnderLibraryNamespace() throws IOException {
        task.getBundleInfoFqn().set("me.roundaround.roundalib.gen.BundleInfo");
        task.getGroupId().set("com.example");
        task.getModId().set("testmod");
        task.getModVersion().set("0.1.0");
        task.getMinecraftVersion().set("26.1");
        task.getFullVersion().set("0.1.0+26.1");
        task.getOutputDirectory().set(tempDir);

        task.generate();

        Path expected = tempDir.toPath()
                .resolve("me/roundaround/roundalib/gen/BundleInfo.java");
        assertTrue(Files.exists(expected),
                "BundleInfo source written under the LIBRARY's namespace, not the consumer's. "
                        + "(The Shadow JAR step relocates it to the consumer namespace.)");
    }

    @Test
    void emittedSourceContainsConsumerIdentityFields() throws IOException {
        task.getBundleInfoFqn().set("me.roundaround.roundalib.gen.BundleInfo");
        task.getGroupId().set("com.example");
        task.getModId().set("testmod");
        task.getModVersion().set("0.1.0");
        task.getMinecraftVersion().set("26.1");
        task.getFullVersion().set("0.1.0+26.1");
        task.getOutputDirectory().set(tempDir);

        task.generate();

        String source = Files.readString(tempDir.toPath()
                .resolve("me/roundaround/roundalib/gen/BundleInfo.java"));
        assertTrue(source.contains("package me.roundaround.roundalib.gen;"),
                "package declaration matches FQN: " + source);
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
                "@NotNull annotations on String fields per SPEC §5.7: " + source);
    }

    @Test
    void supportsAlternativeLibraryCoordinates() throws IOException {
        // Different library coordinates — confirms the FQN parameter is honored.
        task.getBundleInfoFqn().set("me.roundaround.trove.gen.BundleInfo");
        task.getGroupId().set("com.example");
        task.getModId().set("testmod");
        task.getModVersion().set("0.1.0");
        task.getMinecraftVersion().set("26.1");
        task.getFullVersion().set("0.1.0+26.1");
        task.getOutputDirectory().set(tempDir);

        task.generate();

        Path expected = tempDir.toPath().resolve("me/roundaround/trove/gen/BundleInfo.java");
        assertTrue(Files.exists(expected), "Trove namespace honored");

        String source = Files.readString(expected);
        assertTrue(source.contains("package me.roundaround.trove.gen;"),
                "Package matches Trove FQN: " + source);
    }

    @Test
    void rejectsMalformedFqn() {
        task.getBundleInfoFqn().set("NoPackageHere");
        task.getGroupId().set("com.example");
        task.getModId().set("testmod");
        task.getModVersion().set("0.1.0");
        task.getMinecraftVersion().set("26.1");
        task.getFullVersion().set("0.1.0+26.1");
        task.getOutputDirectory().set(tempDir);

        assertThrows(IllegalStateException.class, task::generate,
                "FQN without a dot is rejected — package is required");
    }

    @Test
    void escapesSpecialCharactersInStringLiterals() throws IOException {
        task.getBundleInfoFqn().set("me.roundaround.roundalib.gen.BundleInfo");
        task.getGroupId().set("com.example");
        // Null character in identifiers isn't realistic but quoting must handle
        // backslash + quote characters cleanly. Use a fullVersion containing both.
        task.getModId().set("testmod");
        task.getModVersion().set("0.1.0\"with\\escapes");
        task.getMinecraftVersion().set("26.1");
        task.getFullVersion().set("0.1.0+26.1");
        task.getOutputDirectory().set(tempDir);

        task.generate();

        String source = Files.readString(tempDir.toPath()
                .resolve("me/roundaround/roundalib/gen/BundleInfo.java"));
        assertTrue(source.contains("VERSION = \"0.1.0\\\"with\\\\escapes\";"),
                "Quote and backslash escaped in string literal: " + source);
    }

    @Test
    void rerunOverwritesExistingFile() throws IOException {
        task.getBundleInfoFqn().set("me.roundaround.roundalib.gen.BundleInfo");
        task.getGroupId().set("com.example");
        task.getModId().set("testmod");
        task.getModVersion().set("0.1.0");
        task.getMinecraftVersion().set("26.1");
        task.getFullVersion().set("0.1.0+26.1");
        task.getOutputDirectory().set(tempDir);

        task.generate();
        // Second run with a different MOD_ID — overwrites cleanly.
        task.getModId().set("renamed");
        task.generate();

        String source = Files.readString(tempDir.toPath()
                .resolve("me/roundaround/roundalib/gen/BundleInfo.java"));
        assertTrue(source.contains("MOD_ID = \"renamed\""),
                "Second run overwrote the file: " + source);
    }
}
