package me.roundaround.allay.config;

import me.roundaround.allay.dsl.LibraryIdentity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Direct test of {@link LibraryBundleConfigurator#rewriteLibraryResources} —
 * the {@code doLast} hook that Shadow's bytecode-only relocation can't
 * cover. Builds fixture JARs in a temp dir and asserts that the rewrite
 * touches the right files (and only those).
 *
 * <p>Phase 2 (AL-002): per-library identity is passed in as a
 * {@link LibraryIdentity} collection so the rewriter can apply the
 * package-prefix substitution once per bundled library — each test below
 * uses a single-element list for a {@code samplelib}-only consumer.
 */
class LibraryBundleConfiguratorRelocateTest {

    @TempDir
    File tempDir;

    private static final LibraryIdentity SAMPLELIB =
            new LibraryIdentity("me.roundaround", "samplelib");

    @Test
    void rewritesPackagePrefixInMixinsJsonAndConsumerManifest() throws IOException {
        File jar = new File(tempDir, "shaded.jar");
        writeJar(jar, Map.of(
                "fabric.mod.json", """
                        {"id":"testmod","mixins":["testmod.samplelib.core.mixins.json"]}
                        """,
                "testmod.samplelib.core.mixins.json", """
                        {"package":"me.roundaround.samplelib.core.mixin","mixins":["FooMixin"]}
                        """,
                "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nAllay-Plugin-Version: 0.1.0\n\n"
        ));

        LibraryBundleConfigurator.rewriteLibraryResources(
                jar, "fabric.mod.json", "com.example", "testmod", List.of(SAMPLELIB));

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String mixinAfter = Files.readString(fs.getPath("/testmod.samplelib.core.mixins.json"));
            assertTrue(mixinAfter.contains("\"package\":\"com.example.testmod.samplelib.core.mixin\""),
                    "mixin config package rewritten: " + mixinAfter);

            String manifestAfter = Files.readString(fs.getPath("/fabric.mod.json"));
            assertEquals("""
                    {"id":"testmod","mixins":["testmod.samplelib.core.mixins.json"]}
                    """.trim(), manifestAfter.trim(),
                    "Consumer manifest preserved when no original-prefix occurrence: " + manifestAfter);

            String mfAfter = Files.readString(fs.getPath("/META-INF/MANIFEST.MF"));
            assertTrue(mfAfter.contains("Allay-Plugin-Version: 0.1.0"),
                    "MANIFEST.MF untouched: " + mfAfter);
        }
    }

    @Test
    void rewriteAlsoTouchesNeoForgeTomlManifest() throws IOException {
        File jar = new File(tempDir, "shaded-neoforge.jar");
        writeJar(jar, Map.of(
                "META-INF/neoforge.mods.toml", """
                        modLoader = "javafml"
                        [[mixins]]
                        config = "me.roundaround.samplelib.core.mixin.config"
                        """,
                "testmod.samplelib.core.mixins.json", """
                        {"package":"me.roundaround.samplelib.core.mixin"}
                        """
        ));

        LibraryBundleConfigurator.rewriteLibraryResources(
                jar, "META-INF/neoforge.mods.toml", "com.example", "testmod", List.of(SAMPLELIB));

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String tomlAfter = Files.readString(fs.getPath("/META-INF/neoforge.mods.toml"));
            assertTrue(tomlAfter.contains("com.example.testmod.samplelib.core.mixin.config"),
                    "TOML manifest path correctly rewritten: " + tomlAfter);
        }
    }

    @Test
    void absentManifestIsNotAnError() throws IOException {
        File jar = new File(tempDir, "shaded-sources.jar");
        writeJar(jar, Map.of(
                "testmod.samplelib.core.mixins.json", """
                        {"package":"me.roundaround.samplelib.core.mixin"}
                        """
        ));

        LibraryBundleConfigurator.rewriteLibraryResources(
                jar, "fabric.mod.json", "com.example", "testmod", List.of(SAMPLELIB));

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String mixinAfter = Files.readString(fs.getPath("/testmod.samplelib.core.mixins.json"));
            assertTrue(mixinAfter.contains("com.example.testmod.samplelib.core.mixin"),
                    "Mixin config still rewritten when manifest absent: " + mixinAfter);
        }
    }

    @Test
    void rewritesSlashedFqnInFabricInjectedInterfacesMap() throws IOException {
        File jar = new File(tempDir, "shaded-fabric-iface.jar");
        writeJar(jar, Map.of(
                "fabric.mod.json", """
                        {
                          "id": "testmod",
                          "custom": {
                            "loom:injected_interfaces": {
                              "net/minecraft/client/gui/components/AbstractWidget": [
                                "me/roundaround/samplelib/client/gui/widget/LayoutElementExt"
                              ]
                            }
                          }
                        }
                        """
        ));

        LibraryBundleConfigurator.rewriteLibraryResources(
                jar, "fabric.mod.json", "com.example", "testmod", List.of(SAMPLELIB));

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String manifestAfter = Files.readString(fs.getPath("/fabric.mod.json"));
            assertTrue(manifestAfter.contains(
                            "com/example/testmod/samplelib/client/gui/widget/LayoutElementExt"),
                    "library interface FQN rewritten to post-relocation slashed form: "
                            + manifestAfter);
            assertTrue(!manifestAfter.contains("me/roundaround/samplelib/"),
                    "no occurrence of pre-relocation slashed prefix remains: "
                            + manifestAfter);
        }
    }

    @Test
    void rewritesSlashedFqnInTomlSidecarInjectedInterfacesJson() throws IOException {
        File jar = new File(tempDir, "shaded-toml-iface.jar");
        writeJar(jar, Map.of(
                "META-INF/neoforge.mods.toml", """
                        modLoader = "javafml"
                        [[mods]]
                        modId = "testmod"
                        interfaceInjections = "META-INF/interface_injections.json"
                        """,
                "META-INF/interface_injections.json", """
                        {
                          "net/minecraft/client/gui/components/AbstractWidget": [
                            "me/roundaround/samplelib/client/gui/widget/LayoutElementExt"
                          ]
                        }
                        """
        ));

        LibraryBundleConfigurator.rewriteLibraryResources(
                jar, "META-INF/neoforge.mods.toml", "com.example", "testmod", List.of(SAMPLELIB));

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String sidecarAfter = Files.readString(
                    fs.getPath("/META-INF/interface_injections.json"));
            assertTrue(sidecarAfter.contains(
                            "com/example/testmod/samplelib/client/gui/widget/LayoutElementExt"),
                    "library interface FQN in TOML sidecar rewritten: " + sidecarAfter);
            assertTrue(!sidecarAfter.contains("me/roundaround/samplelib/"),
                    "no occurrence of pre-relocation slashed prefix remains in sidecar: "
                            + sidecarAfter);
        }
    }

    @Test
    void leavesUnrelatedMixinsJsonUntouched() throws IOException {
        File jar = new File(tempDir, "shaded-mixed.jar");
        writeJar(jar, Map.of(
                "fabric.mod.json", "{\"id\":\"testmod\"}",
                "testmod.app.mixins.json", """
                        {"package":"com.example.testmod.app.mixin","mixins":["AppMixin"]}
                        """
        ));

        LibraryBundleConfigurator.rewriteLibraryResources(
                jar, "fabric.mod.json", "com.example", "testmod", List.of(SAMPLELIB));

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String mixinAfter = Files.readString(fs.getPath("/testmod.app.mixins.json"));
            assertTrue(mixinAfter.contains("\"package\":\"com.example.testmod.app.mixin\""),
                    "Unrelated mixin config left alone: " + mixinAfter);
        }
    }

    @Test
    void multipleLibrariesEachGetTheirOwnPackagePrefixRewrite() throws IOException {
        // Phase 2 multi-library — two libraries, each with its own mixin
        // config + asset path. One pass rewrites both prefixes.
        File jar = new File(tempDir, "shaded-multi.jar");
        writeJar(jar, Map.of(
                "fabric.mod.json", "{\"id\":\"testmod\"}",
                "testmod.lib-a.core.mixins.json",
                "{\"package\":\"com.example.liba.core.mixin\"}",
                "testmod.lib-b.core.mixins.json",
                "{\"package\":\"com.example.libb.core.mixin\"}"
        ));

        LibraryBundleConfigurator.rewriteLibraryResources(
                jar, "fabric.mod.json", "com.example", "testmod",
                List.of(new LibraryIdentity("com.example", "liba"),
                        new LibraryIdentity("com.example", "libb")));

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String mixinA = Files.readString(fs.getPath("/testmod.lib-a.core.mixins.json"));
            String mixinB = Files.readString(fs.getPath("/testmod.lib-b.core.mixins.json"));
            assertTrue(mixinA.contains("com.example.testmod.liba.core.mixin"),
                    "liba mixin config relocated to consumer's namespace: " + mixinA);
            assertTrue(mixinB.contains("com.example.testmod.libb.core.mixin"),
                    "libb mixin config relocated to consumer's namespace: " + mixinB);
        }
    }

    private static void writeJar(File target, Map<String, String> entries) throws IOException {
        try (OutputStream os = Files.newOutputStream(target.toPath());
             JarOutputStream jos = new JarOutputStream(os)) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                jos.putNextEntry(new JarEntry(e.getKey()));
                jos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
        }
    }
}
