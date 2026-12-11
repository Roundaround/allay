package me.roundaround.allay.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link GameTestConfigurator#stampMixinConfigs}: on Forge the relocated game-test jar's mixin configs only load
 * when its manifest lists them.
 */
class GameTestMixinConfigsTest {

    @TempDir
    File dir;

    @Test
    void listsRootMixinConfigsAndKeepsOtherAttributes() throws IOException {
        File jar = jar(Map.of(
                "trovegametest.mixins.json", "{}",
                "a.mixins.json", "{}",
                "assets/nested.mixins.json", "{}",
                "Example.class", ""));

        GameTestConfigurator.stampMixinConfigs(jar);

        Attributes main = manifest(jar).getMainAttributes();
        assertEquals("a.mixins.json,trovegametest.mixins.json", main.getValue("MixinConfigs"));
        assertEquals("test", main.getValue("Created-By"));
    }

    @Test
    void leavesJarWithoutMixinConfigsAlone() throws IOException {
        File jar = jar(Map.of("Example.class", ""));

        GameTestConfigurator.stampMixinConfigs(jar);

        assertNull(manifest(jar).getMainAttributes().getValue("MixinConfigs"));
    }

    private File jar(Map<String, String> entries) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(new Attributes.Name("Created-By"), "test");
        File jar = new File(dir, "mod-gametest.jar");
        try (OutputStream out = Files.newOutputStream(jar.toPath());
             JarOutputStream jarOut = new JarOutputStream(out, manifest)) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                jarOut.putNextEntry(new ZipEntry(entry.getKey()));
                jarOut.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                jarOut.closeEntry();
            }
        }
        return jar;
    }

    private static Manifest manifest(File jar) throws IOException {
        try (JarFile jarFile = new JarFile(jar)) {
            return jarFile.getManifest();
        }
    }
}
