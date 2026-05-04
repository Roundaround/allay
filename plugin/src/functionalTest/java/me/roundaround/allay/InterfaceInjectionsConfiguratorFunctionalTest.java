package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end verification of SPEC §5.13: the updateInterfaceInjections
 * task scans source files, resolves @InjectedInterface ↔ @Mixin pairings,
 * and writes the result into the source fabric.mod.json under
 * {@code custom.loom:injected_interfaces}.
 */
class InterfaceInjectionsConfiguratorFunctionalTest {
    @TempDir
    File projectDir;

    @Test
    void updateInterfaceInjectionsRegisteredUnderAllayGroup() throws IOException {
        writeBuild("");
        String out = run("tasks", "--group", "Allay", "--all").getOutput();
        assertTrue(out.contains("updateInterfaceInjections"),
                "updateInterfaceInjections registered in the Allay task group: " + out);
    }

    @Test
    void runWithEmptySourceTreeIsANoOp() throws IOException {
        writeBuild("");
        // No source files yet — task runs cleanly and reports zero entries.
        String out = run("updateInterfaceInjections").getOutput();
        assertTrue(out.contains("scanned 0 source file(s)") || out.contains("scanned 0 source files")
                        || out.contains("resolved 0 interface"),
                "Empty source tree handled cleanly: " + out);
    }

    @Test
    void scansSourcesResolvesEntriesAndWritesFabricModJson() throws IOException {
        // Layout: one @InjectedInterface, one @Mixin that implements it.
        File srcDir = new File(projectDir, "src/main/java/com/example/testmod");
        srcDir.mkdirs();
        write(new File(srcDir, "Mountable.java"), """
                package com.example.testmod;

                import me.roundaround.allay.api.InjectedInterface;

                @InjectedInterface
                public interface Mountable {
                    void mount();
                }
                """);

        File mixinDir = new File(projectDir, "src/main/java/com/example/testmod/mixin");
        mixinDir.mkdirs();
        write(new File(mixinDir, "EntityMixin.java"), """
                package com.example.testmod.mixin;

                import com.example.testmod.Mountable;
                import net.minecraft.entity.Entity;
                import org.spongepowered.asm.mixin.Mixin;

                @Mixin(Entity.class)
                public abstract class EntityMixin implements Mountable {
                    @Override
                    public void mount() {}
                }
                """);

        // Source manifest must exist for the task to write into it.
        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "fabric.mod.json"), """
                {
                  "schemaVersion": 1,
                  "id": "testmod"
                }
                """);

        writeBuild("");
        String out = run("updateInterfaceInjections").getOutput();
        assertTrue(out.contains("resolved 1 interface"),
                "Lifecycle log mentions one resolved interface: " + out);

        // fabric.mod.json patched in place under src/main/resources.
        String content = Files.readString(new File(resourcesDir, "fabric.mod.json").toPath());
        assertTrue(content.contains("loom:injected_interfaces"),
                "loom:injected_interfaces key written: " + content);
        assertTrue(content.contains("net/minecraft/entity/Entity"),
                "Target keyed by slashed FQN: " + content);
        assertTrue(content.contains("com/example/testmod/Mountable"),
                "Interface listed under target: " + content);
    }

    @Test
    void noMatchingMixinLeavesManifestUntouched() throws IOException {
        // @InjectedInterface declared but no mixin implements it — nothing to inject.
        File srcDir = new File(projectDir, "src/main/java/com/example/testmod");
        srcDir.mkdirs();
        write(new File(srcDir, "Mountable.java"), """
                package com.example.testmod;

                import me.roundaround.allay.api.InjectedInterface;

                @InjectedInterface
                public interface Mountable {}
                """);

        File resourcesDir = new File(projectDir, "src/main/resources");
        resourcesDir.mkdirs();
        String originalManifest = """
                {
                  "schemaVersion": 1,
                  "id": "testmod"
                }
                """;
        write(new File(resourcesDir, "fabric.mod.json"), originalManifest);

        writeBuild("");
        run("updateInterfaceInjections");

        String content = Files.readString(new File(resourcesDir, "fabric.mod.json").toPath());
        assertFalse(content.contains("loom:injected_interfaces"),
                "Manifest unchanged when no resolved entries: " + content);
    }

    @Test
    void neoforgeLoaderWritesTomlKeyAndJsonSidecar() throws IOException {
        // NeoForge declares interface injection via an `interfaceInjections = "..."`
        // key on the [[mods]] entry in neoforge.mods.toml, pointing at a
        // sidecar JSON file with the same shape Loom uses for Fabric.
        File srcDir = new File(projectDir, "src/main/java/com/example/testmod");
        srcDir.mkdirs();
        write(new File(srcDir, "Mountable.java"), """
                package com.example.testmod;

                import me.roundaround.allay.api.InjectedInterface;

                @InjectedInterface
                public interface Mountable {}
                """);
        File mixinDir = new File(projectDir, "src/main/java/com/example/testmod/mixin");
        mixinDir.mkdirs();
        write(new File(mixinDir, "EntityMixin.java"), """
                package com.example.testmod.mixin;

                import com.example.testmod.Mountable;
                import net.minecraft.entity.Entity;
                import org.spongepowered.asm.mixin.Mixin;

                @Mixin(Entity.class)
                public abstract class EntityMixin implements Mountable {}
                """);

        // Source manifest must exist for the task to write into it.
        File resourcesDir = new File(projectDir, "src/main/resources/META-INF");
        resourcesDir.mkdirs();
        write(new File(resourcesDir, "neoforge.mods.toml"), """
                modLoader = "javafml"
                loaderVersion = "[1,)"

                [[mods]]
                modId = "testmod"
                version = "0.1.0"
                """);

        writeBuild("");
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=21.0.0
                loader=neoforge
                """);

        String out = run("updateInterfaceInjections").getOutput();
        assertTrue(out.contains("BUILD SUCCESSFUL"),
                "NeoForge interface injection writes cleanly: " + out);
        assertTrue(out.contains("interface_injections.json"),
                "Sidecar write logged: " + out);

        // The TOML manifest gained the interfaceInjections key.
        String manifest = java.nio.file.Files.readString(
                new File(resourcesDir, "neoforge.mods.toml").toPath());
        assertTrue(manifest.contains("interfaceInjections"),
                "interfaceInjections key added to [[mods]]: " + manifest);
        assertTrue(manifest.contains("META-INF/interface_injections.json"),
                "Key points at conventional sidecar path: " + manifest);

        // The sidecar JSON exists with the expected layout.
        File sidecar = new File(projectDir, "src/main/resources/META-INF/interface_injections.json");
        assertTrue(sidecar.exists(),
                "Sidecar JSON written: " + sidecar);
        String json = java.nio.file.Files.readString(sidecar.toPath());
        assertTrue(json.contains("\"net/minecraft/entity/Entity\""),
                "Target keyed by slashed FQN: " + json);
        assertTrue(json.contains("\"com/example/testmod/Mountable\""),
                "Interface listed under target: " + json);
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private void writeBuild(String extraScript) throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-injections-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                """ + extraScript);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """);
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
