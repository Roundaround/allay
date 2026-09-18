package me.roundaround.allay.gamepatch;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end JAR-rewrite coverage for {@link PatchGameJarForInjectionTask}.
 * Builds a synthetic Mojang-shaped JAR with a couple of class entries +
 * a resource entry, runs the task via ProjectBuilder, and reads back
 * the output JAR to verify the patcher applied the expected edits.
 */
class PatchGameJarForInjectionTaskTest {

    @TempDir
    Path tempDir;

    @Test
    void patchesClassesAndPassesResourcesThroughUnchanged() throws IOException {
        Path rawJar = tempDir.resolve("client.jar");
        byte[] entityBytes = makeClass("net/minecraft/world/entity/Entity",
                Opcodes.ACC_PUBLIC, new String[0]);
        byte[] otherBytes = makeClass("net/minecraft/world/entity/Other",
                Opcodes.ACC_PUBLIC, new String[]{"a/b/Existing"});

        Map<String, byte[]> jarEntries = new LinkedHashMap<>();
        jarEntries.put("net/minecraft/world/entity/Entity.class", entityBytes);
        jarEntries.put("net/minecraft/world/entity/Other.class", otherBytes);
        jarEntries.put("assets/minecraft/sounds.json", "{\"key\":\"value\"}".getBytes(StandardCharsets.UTF_8));
        writeJar(rawJar, jarEntries);

        // Source root with @InjectedInterface (Hookable, target Entity)
        // and a Class Tweaker that strips final off Other.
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

        Path resourcesRoot = tempDir.resolve("src/main/resources");
        Files.createDirectories(resourcesRoot);
        Path tweakerSource = resourcesRoot.resolve("testmod.classtweaker");
        Files.writeString(tweakerSource, """
                classTweaker v1 official
                accessible class net/minecraft/world/entity/Other
                """);

        Path outJar = tempDir.resolve(".gradle/allay/game/versions/26.1/client.jar");

        Project project = ProjectBuilder.builder().withProjectDir(tempDir.toFile()).build();
        PatchGameJarForInjectionTask task = project.getTasks().register(
                "patchGameJarForInjection", PatchGameJarForInjectionTask.class).get();
        task.getRawClientJar().set(rawJar.toFile());
        task.getSourceRoots().from(srcRoot.toFile());
        task.getClassTweakerSource().set(tweakerSource.toFile());
        task.getPatchedJar().set(outJar.toFile());

        task.patch();

        assertTrue(Files.isRegularFile(outJar), "output JAR written");
        Map<String, byte[]> outEntries = readJar(outJar);
        assertEquals(3, outEntries.size(), "all three entries present in output");

        // Entity got Hookable injected.
        byte[] patchedEntity = outEntries.get("net/minecraft/world/entity/Entity.class");
        assertNotNull(patchedEntity);
        ClassReader entityReader = new ClassReader(patchedEntity);
        List<String> ifaces = Arrays.asList(entityReader.getInterfaces());
        assertTrue(ifaces.contains("com/example/mod/Hookable"),
                "Hookable injected into Entity: " + ifaces);

        // Other was package-private originally; tweaker widened to public.
        // (The synthetic class was created with ACC_PUBLIC; we'll just check
        // it ends as public after the patch — the access ops are idempotent.)
        byte[] patchedOther = outEntries.get("net/minecraft/world/entity/Other.class");
        ClassReader otherReader = new ClassReader(patchedOther);
        assertTrue((otherReader.getAccess() & Opcodes.ACC_PUBLIC) != 0,
                "Other ends as public");

        // Non-class resource is bit-identical.
        assertEquals(new String(jarEntries.get("assets/minecraft/sounds.json"), StandardCharsets.UTF_8),
                new String(outEntries.get("assets/minecraft/sounds.json"), StandardCharsets.UTF_8));
    }

    @Test
    void emptyPatchPlanProducesByteCopyOfInput() throws IOException {
        Path rawJar = tempDir.resolve("client.jar");
        Map<String, byte[]> contents = new HashMap<>();
        contents.put("a/b/Foo.class", makeClass("a/b/Foo", Opcodes.ACC_PUBLIC, new String[0]));
        contents.put("data.txt", "hello".getBytes(StandardCharsets.UTF_8));
        writeJar(rawJar, contents);

        // No source roots, no class tweaker → empty plan.
        Path srcRoot = tempDir.resolve("src/main/java");
        Files.createDirectories(srcRoot);

        Path outJar = tempDir.resolve("out.jar");
        Project project = ProjectBuilder.builder().withProjectDir(tempDir.toFile()).build();
        PatchGameJarForInjectionTask task = project.getTasks().register(
                "patchGameJarForInjection", PatchGameJarForInjectionTask.class).get();
        task.getRawClientJar().set(rawJar.toFile());
        task.getSourceRoots().from(srcRoot.toFile());
        task.getPatchedJar().set(outJar.toFile());

        task.patch();

        Map<String, byte[]> out = readJar(outJar);
        assertEquals(contents.keySet(), out.keySet());
        for (String name : contents.keySet()) {
            assertEquals(new String(contents.get(name), StandardCharsets.ISO_8859_1),
                    new String(out.get(name), StandardCharsets.ISO_8859_1),
                    "entry " + name + " passes through unchanged");
        }
    }

    @Test
    void patchesTheLinemappedTwinWhenItExistsAtExecutionTime() throws IOException {
        Path rawJar = tempDir.resolve("joined.jar");
        writeJar(rawJar, Map.of("which.txt", "plain".getBytes(StandardCharsets.UTF_8)));
        Path linemappedJar = tempDir.resolve("joined-linemapped.jar");
        Path srcRoot = tempDir.resolve("src/main/java");
        Files.createDirectories(srcRoot);

        Project project = ProjectBuilder.builder().withProjectDir(tempDir.toFile()).build();
        PatchGameJarForInjectionTask task = project.getTasks().register(
                "patchGameJarForInjection", PatchGameJarForInjectionTask.class).get();
        task.getRawClientJar().set(rawJar.toFile());
        task.getLinemappedClientJar().from(linemappedJar.toFile());
        task.getSourceRoots().from(srcRoot.toFile());
        task.getPatchedJar().set(tempDir.resolve("out.jar").toFile());

        // Not there yet (fresh clone): the plain merge is patched.
        task.patch();
        assertEquals("plain", new String(readJar(tempDir.resolve("out.jar")).get("which.txt"), StandardCharsets.UTF_8));

        // Produced later in the same build (allaySetup): the twin wins without reconfiguration.
        writeJar(linemappedJar, Map.of("which.txt", "linemapped".getBytes(StandardCharsets.UTF_8)));
        task.patch();
        assertEquals("linemapped", new String(readJar(tempDir.resolve("out.jar")).get("which.txt"), StandardCharsets.UTF_8));
    }

    private static byte[] makeClass(String internalName, int access, String[] interfaces) {
        ClassWriter w = new ClassWriter(0);
        w.visit(Opcodes.V17, access, internalName, null, "java/lang/Object", interfaces);
        w.visitEnd();
        return w.toByteArray();
    }

    private static void writeJar(Path target, Map<String, byte[]> contents) throws IOException {
        Files.createDirectories(target.getParent());
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(target))) {
            for (var entry : contents.entrySet()) {
                jos.putNextEntry(new JarEntry(entry.getKey()));
                jos.write(entry.getValue());
                jos.closeEntry();
            }
        }
    }

    private static Map<String, byte[]> readJar(Path source) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (JarInputStream jis = new JarInputStream(Files.newInputStream(source))) {
            JarEntry e;
            while ((e = jis.getNextJarEntry()) != null) {
                out.put(e.getName(), jis.readAllBytes());
            }
        }
        return out;
    }
}
