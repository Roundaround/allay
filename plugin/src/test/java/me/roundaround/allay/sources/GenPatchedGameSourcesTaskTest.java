package me.roundaround.allay.sources;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end JAR-rewrite coverage for {@link GenPatchedGameSourcesTask}.
 * Walks a synthetic raw-sources JAR through the patcher and verifies
 * the output JAR contains the expected per-class modifications.
 */
class GenPatchedGameSourcesTaskTest {

    @TempDir
    Path tempDir;

    @Test
    void patchesMatchingClassAndPassesOthersThrough() throws IOException {
        // Build a synthetic raw-sources JAR with three entries:
        //   - a .java for the target class (gets a patch)
        //   - a .java for an unrelated class (passes through)
        //   - a non-.java resource (passes through verbatim)
        Path rawJar = tempDir.resolve("client.jar");
        Map<String, String> contents = new HashMap<>();
        contents.put("net/minecraft/world/entity/Entity.java", """
                package net.minecraft.world.entity;

                public abstract class Entity {
                    private int posX;
                }
                """);
        contents.put("net/minecraft/world/entity/Other.java", """
                package net.minecraft.world.entity;

                public class Other {
                }
                """);
        // Non-Java entry — must be bit-identical in the output.
        contents.put("data/resources.json", "{\"key\":\"value\"}");
        writeJar(rawJar, contents);

        // Source root: a single Java file declaring @InjectedInterface
        // on com.example.mod.Hookable and a @Mixin(Entity.class) class
        // that implements Hookable.
        Path srcRoot = tempDir.resolve("src/main/java");
        Files.createDirectories(srcRoot.resolve("com/example/mod"));
        Files.writeString(srcRoot.resolve("com/example/mod/Hookable.java"), """
                package com.example.mod;

                import me.roundaround.allay.api.InjectedInterface;

                @InjectedInterface
                public interface Hookable {
                    default int getPosX() {
                        return 0;
                    }
                }
                """);
        Files.createDirectories(srcRoot.resolve("com/example/mod/mixin"));
        Files.writeString(srcRoot.resolve("com/example/mod/mixin/EntityMixin.java"), """
                package com.example.mod.mixin;

                import com.example.mod.Hookable;
                import net.minecraft.world.entity.Entity;
                import org.spongepowered.asm.mixin.Mixin;

                @Mixin(Entity.class)
                public class EntityMixin implements Hookable {
                }
                """);

        // Class tweaker: widen the private posX field to public.
        Path resourcesRoot = tempDir.resolve("src/main/resources");
        Files.createDirectories(resourcesRoot);
        Path tweakerSource = resourcesRoot.resolve("testmod.classtweaker");
        Files.writeString(tweakerSource, """
                classTweaker v1 official
                accessible field net/minecraft/world/entity/Entity posX I
                """);

        Path outJar = tempDir.resolve(".gradle/allay/sources/26.1/client-patched-sources.jar");
        Path reportDir = tempDir.resolve(".gradle/allay/sources/26.1/report");

        Project project = ProjectBuilder.builder().withProjectDir(tempDir.toFile()).build();
        GenPatchedGameSourcesTask task = project.getTasks().register(
                "genPatchedGameSources", GenPatchedGameSourcesTask.class).get();
        task.getRawSourcesJar().set(rawJar.toFile());
        task.getSourceRoots().from(srcRoot.toFile());
        task.getClassTweakerSource().set(tweakerSource.toFile());
        task.getPatchedSourcesJar().set(outJar.toFile());
        task.getReportDir().set(reportDir.toFile());

        task.patch();

        // Output JAR exists and contains all three entries.
        assertTrue(Files.isRegularFile(outJar), "output JAR written");
        Map<String, String> outContents = readJar(outJar);
        assertEquals(3, outContents.size(), "all three entries present in output");

        String patchedEntity = outContents.get("net/minecraft/world/entity/Entity.java");
        assertTrue(patchedEntity.contains("implements Hookable"),
                "implements clause added on Entity: " + patchedEntity);
        assertTrue(patchedEntity.contains("import com.example.mod.Hookable;"),
                "import added on Entity: " + patchedEntity);
        assertTrue(patchedEntity.contains("public int posX"),
                "field visibility widened: " + patchedEntity);

        // Other.java has no edits planned — pass-through verbatim.
        assertEquals(contents.get("net/minecraft/world/entity/Other.java"),
                outContents.get("net/minecraft/world/entity/Other.java"));
        // The non-.java resource is bit-identical.
        assertEquals(contents.get("data/resources.json"),
                outContents.get("data/resources.json"));

        // Report sidecar populated.
        Path reportFile = reportDir.resolve("patched-sources.txt");
        assertTrue(Files.isRegularFile(reportFile), "report file written");
        String report = Files.readString(reportFile);
        assertTrue(report.contains("net.minecraft.world.entity.Entity"),
                "report names the targeted class: " + report);
    }

    @Test
    void emptyPlanProducesPassthroughCopy() throws IOException {
        Path rawJar = tempDir.resolve("client.jar");
        Map<String, String> contents = Map.of(
                "Foo.java", "public class Foo {}",
                "data.txt", "hello"
        );
        writeJar(rawJar, contents);

        Path srcRoot = tempDir.resolve("src/main/java");
        Files.createDirectories(srcRoot);

        Path outJar = tempDir.resolve("out.jar");

        Project project = ProjectBuilder.builder().withProjectDir(tempDir.toFile()).build();
        GenPatchedGameSourcesTask task = project.getTasks().register(
                "genPatchedGameSources", GenPatchedGameSourcesTask.class).get();
        task.getRawSourcesJar().set(rawJar.toFile());
        task.getSourceRoots().from(srcRoot.toFile());
        task.getPatchedSourcesJar().set(outJar.toFile());
        task.getReportDir().set(tempDir.resolve("report").toFile());

        task.patch();

        Map<String, String> outContents = readJar(outJar);
        assertEquals(contents, outContents, "every entry passes through unchanged");
    }

    private static void writeJar(Path target, Map<String, String> contents) throws IOException {
        Files.createDirectories(target.getParent());
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(target))) {
            for (var entry : contents.entrySet()) {
                jos.putNextEntry(new JarEntry(entry.getKey()));
                jos.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
        }
    }

    private static Map<String, String> readJar(Path source) throws IOException {
        Map<String, String> out = new HashMap<>();
        try (JarInputStream jis = new JarInputStream(Files.newInputStream(source))) {
            JarEntry e;
            while ((e = jis.getNextJarEntry()) != null) {
                out.put(e.getName(), readAll(jis));
            }
        }
        return out;
    }

    private static String readAll(InputStream in) throws IOException {
        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
}
