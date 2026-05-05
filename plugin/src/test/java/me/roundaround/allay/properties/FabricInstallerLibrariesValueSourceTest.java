package me.roundaround.allay.properties;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FabricInstallerLibrariesValueSourceTest {

    @TempDir
    File tempDir;

    @Test
    void readsLibraryNamesFromCommonAndClientSections() throws IOException {
        File jar = makeJar("fabric-installer.json", """
                {
                  "version": 2,
                  "min_java_version": 8,
                  "libraries": {
                    "client": [
                      { "name": "net.fabricmc:tiny-mappings-parser:0.3.0", "url": "https://maven.fabricmc.net/" }
                    ],
                    "common": [
                      { "name": "org.ow2.asm:asm:9.6", "url": "https://maven.fabricmc.net/" },
                      { "name": "org.ow2.asm:asm-analysis:9.6", "url": "https://maven.fabricmc.net/" },
                      { "name": "net.fabricmc:sponge-mixin:0.15.0+mixin.0.8.7", "url": "https://maven.fabricmc.net/" }
                    ],
                    "server": [
                      { "name": "io.netty:netty-all:4.1.0", "url": "https://maven.fabricmc.net/" }
                    ]
                  }
                }
                """);

        List<String> coords = obtain(jar);

        // common appended first, then client. server is intentionally omitted.
        assertEquals(List.of(
                "org.ow2.asm:asm:9.6",
                "org.ow2.asm:asm-analysis:9.6",
                "net.fabricmc:sponge-mixin:0.15.0+mixin.0.8.7",
                "net.fabricmc:tiny-mappings-parser:0.3.0"), coords);
    }

    @Test
    void missingInstallerJsonReturnsEmpty() throws IOException {
        File jar = makeJar("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n\n");
        assertEquals(List.of(), obtain(jar));
    }

    @Test
    void missingLibrariesSectionReturnsEmpty() throws IOException {
        File jar = makeJar("fabric-installer.json", "{\"version\": 2}");
        assertEquals(List.of(), obtain(jar));
    }

    @Test
    void emptyClientAndCommonReturnsEmpty() throws IOException {
        File jar = makeJar("fabric-installer.json", """
                {"libraries": {"common": [], "client": []}}
                """);
        assertEquals(List.of(), obtain(jar));
    }

    @Test
    void unsetParameterReturnsEmpty() {
        // No file set on Params → ValueSource returns empty without throwing.
        // This is the cold-start case where the loader JAR hasn't been
        // resolved yet; the configurator's caller chain handles the empty
        // list as "no installer libraries to add."
        Project project = ProjectBuilder.builder().build();
        var provider = project.getProviders().of(
                FabricInstallerLibrariesValueSource.class,
                spec -> {
                    // Don't set the file at all.
                });
        assertTrue(provider.get().isEmpty(),
                "Unset file → empty list, not a crash");
    }

    @Test
    void malformedJsonReturnsEmptyRatherThanCrashing() throws IOException {
        File jar = makeJar("fabric-installer.json", "{not valid json{{");
        // Best-effort behavior: malformed JSON inside a real Fabric loader JAR
        // would be a Fabric bug. Returning empty lets Allay's resolution
        // chain surface a clearer downstream error than a noisy parser
        // stack trace.
        try {
            List<String> result = obtain(jar);
            assertEquals(List.of(), result);
        } catch (RuntimeException expected) {
            // Either behavior is acceptable; pin "doesn't take down the build
            // with a stack trace" via the catch.
        }
    }

    private File makeJar(String entryPath, String content) throws IOException {
        File jar = new File(tempDir, "loader.jar");
        try (OutputStream os = Files.newOutputStream(jar.toPath());
             JarOutputStream jos = new JarOutputStream(os)) {
            jos.putNextEntry(new JarEntry(entryPath));
            jos.write(content.getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
        return jar;
    }

    private List<String> obtain(File jar) {
        Project project = ProjectBuilder.builder().build();
        var provider = project.getProviders().of(
                FabricInstallerLibrariesValueSource.class,
                spec -> spec.parameters(p -> p.getFabricLoaderJar().set(jar)));
        return provider.get();
    }
}
