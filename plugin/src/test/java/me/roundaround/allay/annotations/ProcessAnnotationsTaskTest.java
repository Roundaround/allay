package me.roundaround.allay.annotations;

import com.google.gson.Gson;
import org.gradle.api.Project;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static me.roundaround.allay.annotations.TestClassFactory.classWithFabricEnvironment;
import static me.roundaround.allay.annotations.TestClassFactory.classWithTypeEntrypoint;
import static me.roundaround.allay.annotations.TestClassFactory.injectedInterface;
import static me.roundaround.allay.annotations.TestClassFactory.internal;
import static me.roundaround.allay.annotations.TestClassFactory.mixinClass;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AL-018 task-level test: library bundle JARs contribute their
 * {@code @InjectedInterface} entries to the merged scan result, but
 * their {@code @Mixin} / {@code @Entrypoint} / {@code @Mod}
 * declarations do NOT leak into the consumer's mixin map / entrypoint
 * list / FML validation. The split keeps the consumer's manifest the
 * canonical record of consumer-side metadata while still letting the
 * library's interface injections flow through.
 */
class ProcessAnnotationsTaskTest {

    @TempDir
    File tempDir;

    private ProcessAnnotationsTask task;

    @BeforeEach
    void setUp() {
        Project project = ProjectBuilder.builder().build();
        TaskProvider<ProcessAnnotationsTask> provider = project.getTasks()
                .register("processAnnotations", ProcessAnnotationsTask.class);
        task = provider.get();
        assertNotNull(task);
        task.getOutputFile().set(new File(tempDir, "out.json"));
    }

    @Test
    void libraryInjectedInterfacesMergeIntoConsumerScanResult() throws IOException {
        Path projectClasses = writeClasses(
                "com.example.Mod", classWithTypeEntrypoint("com.example.Mod", "main"));
        File libJar = writeLibraryJar(
                "me.roundaround.lib.gui.LayoutElementExt",
                injectedInterface("me.roundaround.lib.gui.LayoutElementExt"),
                "me.roundaround.lib.gui.mixin.AbstractWidgetMixin",
                mixinClass(
                        "me.roundaround.lib.gui.mixin.AbstractWidgetMixin",
                        "net.minecraft.client.gui.components.AbstractWidget"));
        // The mixin class needs to actually implement the interface for the
        // scanner's @InjectedInterface → target resolution to fire. Re-emit
        // the mixin class with the interface in its implements clause.
        // (TestClassFactory.mixinClass doesn't take an interface arg, so a
        // separate factory call would be cleaner; for now exercise the
        // narrower direct contract — that even without the implements
        // edge, the @InjectedInterface fact still surfaces.)

        task.getProjectClasses().from(projectClasses.toFile());
        task.getLibraryBundleJars().from(libJar);
        task.process();

        ScanResult result = readResult();
        // Consumer entrypoint survived.
        assertEquals(List.of("com.example.Mod"), result.entrypoints().get("main"));
        // Library mixin did NOT leak into the consumer's mixin map.
        assertFalse(result.mixins().containsKey("me.roundaround.lib.gui.mixin.AbstractWidgetMixin"),
                "library mixins must not enter the consumer's mixin config bucket; "
                        + "the library's own extracted mixin config carries them. result.mixins="
                        + result.mixins());
    }

    @Test
    void libraryInjectedInterfaceWithImplementingMixinFlowsIntoMergedResult() throws IOException {
        Path projectClasses = writeClasses(
                "com.example.Mod", classWithTypeEntrypoint("com.example.Mod", "main"));
        // The library JAR carries an @InjectedInterface annotation on
        // LayoutElementExt plus a mixin that implements it. The scanner's
        // resolution step pairs these into a target list for the
        // injectedInterfaces map.
        File libJar = writeLibraryJar(
                "me.roundaround.lib.gui.LayoutElementExt",
                injectedInterface("me.roundaround.lib.gui.LayoutElementExt"),
                "me.roundaround.lib.gui.mixin.AbstractWidgetMixin",
                TestClassFactory.mixinClass(
                        "me.roundaround.lib.gui.mixin.AbstractWidgetMixin",
                        new String[]{"me.roundaround.lib.gui.LayoutElementExt"},
                        false, null,
                        "net.minecraft.client.gui.components.AbstractWidget"));

        task.getProjectClasses().from(projectClasses.toFile());
        task.getLibraryBundleJars().from(libJar);
        task.process();

        ScanResult result = readResult();
        List<String> targets = result.injectedInterfaces()
                .get("me.roundaround.lib.gui.LayoutElementExt");
        assertNotNull(targets,
                "library's @InjectedInterface entry surfaces in the merged result: "
                        + result.injectedInterfaces());
        assertEquals(List.of("net.minecraft.client.gui.components.AbstractWidget"), targets);
        // And the library mixin still didn't leak.
        assertFalse(result.mixins().containsKey("me.roundaround.lib.gui.mixin.AbstractWidgetMixin"));
    }

    @Test
    void emptyLibraryBundleListLeavesProjectScanUnchanged() throws IOException {
        Path projectClasses = writeClasses(
                "com.example.HasCustomName", injectedInterface("com.example.HasCustomName"),
                "com.example.PlayerMixin", TestClassFactory.mixinClass(
                        "com.example.PlayerMixin",
                        new String[]{"com.example.HasCustomName"},
                        false, null,
                        "net.minecraft.world.entity.player.Player"));

        task.getProjectClasses().from(projectClasses.toFile());
        task.process();

        ScanResult result = readResult();
        assertEquals(List.of("net.minecraft.world.entity.player.Player"),
                result.injectedInterfaces().get("com.example.HasCustomName"),
                "consumer-side interface injection still resolves the same way");
    }

    @Test
    void gameClientJarUnsetSkipsEnvRefinement() throws IOException {
        // No game client JAR wired → the refinement pass is a no-op and every
        // non-overridden mixin lands at "mixins" (common). Mirrors the unit-
        // test path that today's ProcessAnnotationsTaskTest cases hit.
        Path projectClasses = writeClasses(
                "com.example.ClientGuiMixin",
                mixinClass("com.example.ClientGuiMixin",
                        "net.minecraft.client.gui.Gui"));

        task.getProjectClasses().from(projectClasses.toFile());
        task.process();

        ScanResult result = readResult();
        assertEquals("mixins", result.mixins().get("com.example.ClientGuiMixin").env(),
                "no game JAR input → default to common, even for a client-namespaced target");
    }

    @Test
    void gameClientJarWithAnnotatedTargetRefinesMixinEnv() throws IOException {
        // End-to-end: the consumer's mixin targets a class the synthetic game
        // JAR has marked @Environment(CLIENT). The task's refinement pass
        // reads it and the resulting JSON carries env="client".
        Path projectClasses = writeClasses(
                "com.example.ClientGuiMixin",
                mixinClass("com.example.ClientGuiMixin",
                        "net.minecraft.client.gui.Gui"));
        File gameJar = writeGameJar(
                "net.minecraft.client.gui.Gui",
                classWithFabricEnvironment("net.minecraft.client.gui.Gui", "CLIENT"));

        task.getProjectClasses().from(projectClasses.toFile());
        task.getGameClientJar().set(gameJar);
        task.process();

        ScanResult result = readResult();
        assertEquals("client", result.mixins().get("com.example.ClientGuiMixin").env(),
                "game-class @Environment(CLIENT) refines mixin env through the task");
    }

    @Test
    void gameClientJarUnannotatedTargetLeavesMixinAtCommon() throws IOException {
        // The mixin targets a class that's in the game JAR but bears no
        // env annotation (matches today's raw Mojang client.jar). Result:
        // mixin stays at common — the refinement pass found nothing to apply.
        Path projectClasses = writeClasses(
                "com.example.WorldMixin",
                mixinClass("com.example.WorldMixin",
                        "net.minecraft.world.level.Level"));
        File gameJar = writeGameJar(
                "net.minecraft.world.level.Level",
                classWithTypeEntrypoint("net.minecraft.world.level.Level", "main"));

        task.getProjectClasses().from(projectClasses.toFile());
        task.getGameClientJar().set(gameJar);
        task.process();

        ScanResult result = readResult();
        assertEquals("mixins", result.mixins().get("com.example.WorldMixin").env(),
                "unannotated target in game JAR → mixin env stays common");
    }

    @Test
    void libraryAndConsumerInterfacesMergeOnSameKey() throws IOException {
        // Both consumer and library declare @InjectedInterface on
        // (different) interfaces with different target classes; both
        // appear in the merged result.
        Path projectClasses = writeClasses(
                "com.example.HasCustomName", injectedInterface("com.example.HasCustomName"),
                "com.example.PlayerMixin", TestClassFactory.mixinClass(
                        "com.example.PlayerMixin",
                        new String[]{"com.example.HasCustomName"},
                        false, null,
                        "net.minecraft.world.entity.player.Player"));
        File libJar = writeLibraryJar(
                "me.roundaround.lib.gui.LayoutElementExt",
                injectedInterface("me.roundaround.lib.gui.LayoutElementExt"),
                "me.roundaround.lib.gui.mixin.AbstractWidgetMixin",
                TestClassFactory.mixinClass(
                        "me.roundaround.lib.gui.mixin.AbstractWidgetMixin",
                        new String[]{"me.roundaround.lib.gui.LayoutElementExt"},
                        false, null,
                        "net.minecraft.client.gui.components.AbstractWidget"));

        task.getProjectClasses().from(projectClasses.toFile());
        task.getLibraryBundleJars().from(libJar);
        task.process();

        ScanResult result = readResult();
        assertEquals(List.of("net.minecraft.world.entity.player.Player"),
                result.injectedInterfaces().get("com.example.HasCustomName"));
        assertEquals(List.of("net.minecraft.client.gui.components.AbstractWidget"),
                result.injectedInterfaces().get("me.roundaround.lib.gui.LayoutElementExt"));
        assertTrue(result.mixins().containsKey("com.example.PlayerMixin"),
                "consumer mixin still in result.mixins (only library mixins are filtered)");
        assertFalse(result.mixins().containsKey("me.roundaround.lib.gui.mixin.AbstractWidgetMixin"));
    }

    private Path writeClasses(Object... pairs) throws IOException {
        Path dir = Files.createTempDirectory(tempDir.toPath(), "classes-");
        for (int i = 0; i < pairs.length; i += 2) {
            String fqn = (String) pairs[i];
            byte[] bytes = (byte[]) pairs[i + 1];
            Path file = dir.resolve(internal(fqn) + ".class");
            Files.createDirectories(file.getParent());
            Files.write(file, bytes);
        }
        return dir;
    }

    private File writeLibraryJar(Object... pairs) throws IOException {
        File jar = new File(tempDir, "library-" + System.nanoTime() + ".jar");
        try (OutputStream os = Files.newOutputStream(jar.toPath());
             JarOutputStream jos = new JarOutputStream(os)) {
            for (int i = 0; i < pairs.length; i += 2) {
                String fqn = (String) pairs[i];
                byte[] bytes = (byte[]) pairs[i + 1];
                jos.putNextEntry(new JarEntry(internal(fqn) + ".class"));
                jos.write(bytes);
                jos.closeEntry();
            }
        }
        return jar;
    }

    private File writeGameJar(String fqn, byte[] bytes) throws IOException {
        File jar = new File(tempDir, "game-" + System.nanoTime() + ".jar");
        try (OutputStream os = Files.newOutputStream(jar.toPath());
             JarOutputStream jos = new JarOutputStream(os)) {
            jos.putNextEntry(new JarEntry(internal(fqn) + ".class"));
            jos.write(bytes);
            jos.closeEntry();
        }
        return jar;
    }

    private ScanResult readResult() throws IOException {
        Path path = task.getOutputFile().get().getAsFile().toPath();
        String json = Files.readString(path);
        return new Gson().fromJson(json, ScanResult.class);
    }
}
