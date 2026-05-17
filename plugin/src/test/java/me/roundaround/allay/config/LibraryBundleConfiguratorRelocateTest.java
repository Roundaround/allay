package me.roundaround.allay.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Direct test of {@link LibraryBundleConfigurator#relocateJsonResources} —
 * the {@code doLast} hook that Shadow's bytecode-only relocation can't
 * cover. Builds fixture JARs in a temp dir and asserts that the rewrite
 * touches the right files (and only those).
 */
class LibraryBundleConfiguratorRelocateTest {

    @TempDir
    File tempDir;

    @Test
    void rewritesPackagePrefixInMixinsJsonAndConsumerManifest() throws IOException {
        File jar = new File(tempDir, "shaded.jar");
        writeJar(jar, Map.of(
                // Consumer's fabric.mod.json — references the relocated package.
                "fabric.mod.json", """
                        {"id":"testmod","mixins":["testmod.roundalib.core.mixins.json"]}
                        """,
                // A bundled mixin config that still mentions the unrelocated namespace.
                "testmod.roundalib.core.mixins.json", """
                        {"package":"me.roundaround.roundalib.core.mixin","mixins":["FooMixin"]}
                        """,
                // META-INF stays untouched (the doLast only walks JAR-root .mixins.json
                // entries and the consumer manifest path; META-INF is out of scope).
                "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nAllay-Plugin-Version: 0.1.0\n\n"
        ));

        LibraryBundleConfigurator.relocateJsonResources(
                jar,
                "fabric.mod.json",
                "me.roundaround.roundalib",
                "com.example.testmod.roundalib");

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String mixinAfter = Files.readString(fs.getPath("/testmod.roundalib.core.mixins.json"));
            assertTrue(mixinAfter.contains("\"package\":\"com.example.testmod.roundalib.core.mixin\""),
                    "mixin config package rewritten: " + mixinAfter);

            String manifestAfter = Files.readString(fs.getPath("/fabric.mod.json"));
            // Manifest only contained the renamed config filename (not the package
            // string itself), so the relocation pass leaves it byte-for-byte equal.
            assertEquals("""
                    {"id":"testmod","mixins":["testmod.roundalib.core.mixins.json"]}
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
                        # Reference to a module under the library's pre-relocation namespace.
                        [[mixins]]
                        config = "me.roundaround.roundalib.core.mixin.config"
                        """,
                "testmod.roundalib.core.mixins.json", """
                        {"package":"me.roundaround.roundalib.core.mixin"}
                        """
        ));

        LibraryBundleConfigurator.relocateJsonResources(
                jar,
                "META-INF/neoforge.mods.toml",
                "me.roundaround.roundalib",
                "com.example.testmod.roundalib");

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String tomlAfter = Files.readString(fs.getPath("/META-INF/neoforge.mods.toml"));
            assertTrue(tomlAfter.contains("com.example.testmod.roundalib.core.mixin.config"),
                    "TOML manifest path correctly rewritten: " + tomlAfter);
        }
    }

    @Test
    void absentManifestIsNotAnError() throws IOException {
        // Sources JAR analog: no consumer manifest, just a couple of .mixins.json.
        File jar = new File(tempDir, "shaded-sources.jar");
        writeJar(jar, Map.of(
                "testmod.roundalib.core.mixins.json", """
                        {"package":"me.roundaround.roundalib.core.mixin"}
                        """
        ));

        LibraryBundleConfigurator.relocateJsonResources(
                jar,
                "fabric.mod.json",
                "me.roundaround.roundalib",
                "com.example.testmod.roundalib");

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String mixinAfter = Files.readString(fs.getPath("/testmod.roundalib.core.mixins.json"));
            assertTrue(mixinAfter.contains("com.example.testmod.roundalib.core.mixin"),
                    "Mixin config still rewritten when manifest absent: " + mixinAfter);
        }
    }

    @Test
    void rewritesSlashedFqnInFabricInjectedInterfacesMap() throws IOException {
        // AL-018: Fabric's loom:injected_interfaces uses slashed FQNs.
        // The relocation pass must rewrite the slashed form so library
        // interfaces (which were relocated by Shadow) still resolve.
        File jar = new File(tempDir, "shaded-fabric-iface.jar");
        writeJar(jar, Map.of(
                "fabric.mod.json", """
                        {
                          "id": "testmod",
                          "custom": {
                            "loom:injected_interfaces": {
                              "net/minecraft/client/gui/components/AbstractWidget": [
                                "me/roundaround/roundalib/client/gui/widget/LayoutElementExt"
                              ]
                            }
                          }
                        }
                        """
        ));

        LibraryBundleConfigurator.relocateJsonResources(
                jar,
                "fabric.mod.json",
                "me.roundaround.roundalib",
                "com.example.testmod.roundalib");

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String manifestAfter = Files.readString(fs.getPath("/fabric.mod.json"));
            assertTrue(manifestAfter.contains(
                            "com/example/testmod/roundalib/client/gui/widget/LayoutElementExt"),
                    "library interface FQN rewritten to post-relocation slashed form: "
                            + manifestAfter);
            assertTrue(!manifestAfter.contains("me/roundaround/roundalib/"),
                    "no occurrence of pre-relocation slashed prefix remains: "
                            + manifestAfter);
        }
    }

    @Test
    void rewritesSlashedFqnInTomlSidecarInjectedInterfacesJson() throws IOException {
        // AL-018: NeoForge / Forge ship the interface-injection map as a
        // sidecar JSON at META-INF/interface_injections.json (referenced
        // from the [[mods]] entry). The doLast hook walks that sidecar
        // explicitly so the slashed FQNs relocate alongside.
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
                            "me/roundaround/roundalib/client/gui/widget/LayoutElementExt"
                          ]
                        }
                        """
        ));

        LibraryBundleConfigurator.relocateJsonResources(
                jar,
                "META-INF/neoforge.mods.toml",
                "me.roundaround.roundalib",
                "com.example.testmod.roundalib");

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String sidecarAfter = Files.readString(
                    fs.getPath("/META-INF/interface_injections.json"));
            assertTrue(sidecarAfter.contains(
                            "com/example/testmod/roundalib/client/gui/widget/LayoutElementExt"),
                    "library interface FQN in TOML sidecar rewritten: " + sidecarAfter);
            assertTrue(!sidecarAfter.contains("me/roundaround/roundalib/"),
                    "no occurrence of pre-relocation slashed prefix remains in sidecar: "
                            + sidecarAfter);
        }
    }

    @Test
    void leavesUnrelatedMixinsJsonUntouched() throws IOException {
        // A consumer-authored mixins.json that references its own package, not
        // the library's — must not be touched.
        File jar = new File(tempDir, "shaded-mixed.jar");
        writeJar(jar, Map.of(
                "fabric.mod.json", "{\"id\":\"testmod\"}",
                "testmod.app.mixins.json", """
                        {"package":"com.example.testmod.app.mixin","mixins":["AppMixin"]}
                        """
        ));

        LibraryBundleConfigurator.relocateJsonResources(
                jar,
                "fabric.mod.json",
                "me.roundaround.roundalib",
                "com.example.testmod.roundalib");

        try (FileSystem fs = FileSystems.newFileSystem(jar.toPath(), (ClassLoader) null)) {
            String mixinAfter = Files.readString(fs.getPath("/testmod.app.mixins.json"));
            assertTrue(mixinAfter.contains("\"package\":\"com.example.testmod.app.mixin\""),
                    "Unrelated mixin config left alone: " + mixinAfter);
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
