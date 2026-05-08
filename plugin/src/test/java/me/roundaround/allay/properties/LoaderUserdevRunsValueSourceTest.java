package me.roundaround.allay.properties;

import me.roundaround.allay.runs.UserdevRunConfig;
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
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoaderUserdevRunsValueSourceTest {

    @TempDir
    File tempDir;

    @Test
    void parsesNeoForge26RunsBlockEndToEnd() throws IOException {
        // Verbatim shape from the bug report's NeoForge 26.1.2.41-beta
        // userdev config.json (stripped to the runs block + a stub libraries
        // entry to exercise the "ignore unrelated keys" path).
        File jar = makeUserdevJar("""
                {
                  "spec": 2,
                  "libraries": ["net.neoforged.fancymodloader:loader:11.0.13"],
                  "runs": {
                    "client": {
                      "singleInstance": true,
                      "main": "net.neoforged.fml.startup.Client",
                      "args": [
                        "--version", "26.1.2.41-beta",
                        "--assetIndex", "{asset_index}",
                        "--assetsDir", "{assets_root}"
                      ],
                      "jvmArgs": [
                        "--sun-misc-unsafe-memory-access=allow",
                        "--enable-native-access=ALL-UNNAMED",
                        "--add-opens",
                        "java.base/java.lang.invoke=ALL-UNNAMED"
                      ],
                      "client": true,
                      "server": false,
                      "env": {
                        "MOD_CLASSES": "{source_roots}"
                      },
                      "props": {
                        "java.net.preferIPv6Addresses": "system",
                        "neoforge.enableGameTest": "true"
                      }
                    },
                    "server": {
                      "main": "net.neoforged.fml.startup.Server",
                      "args": [],
                      "jvmArgs": [],
                      "client": false,
                      "server": true,
                      "env": {},
                      "props": {}
                    }
                  }
                }
                """);

        Map<String, UserdevRunConfig> runs = obtain(jar);

        assertEquals(2, runs.size(), "client + server entries: " + runs);
        UserdevRunConfig client = runs.get("client");
        assertNotNull(client);
        assertTrue(client.isPresent());
        assertEquals("net.neoforged.fml.startup.Client", client.mainClass());
        assertTrue(client.isClient());
        assertFalse(client.isServer());
        assertEquals(List.of(
                "--version", "26.1.2.41-beta",
                "--assetIndex", "{asset_index}",
                "--assetsDir", "{assets_root}"), client.args());
        assertTrue(client.jvmArgs().contains("--enable-native-access=ALL-UNNAMED"));
        assertEquals("system", client.systemProperties().get("java.net.preferIPv6Addresses"));
        assertEquals("true", client.systemProperties().get("neoforge.enableGameTest"));
        assertEquals("{source_roots}", client.environment().get("MOD_CLASSES"),
                "tokens stay unresolved at parse time");

        UserdevRunConfig server = runs.get("server");
        assertEquals("net.neoforged.fml.startup.Server", server.mainClass());
        assertFalse(server.isClient());
        assertTrue(server.isServer());
    }

    @Test
    void missingRunsBlockReturnsEmpty() throws IOException {
        File jar = makeUserdevJar("""
                { "spec": 2, "libraries": ["x:y:1"] }
                """);
        assertTrue(obtain(jar).isEmpty(),
                "userdev with no runs block → empty map, not a crash");
    }

    @Test
    void runEntryWithoutMainIsSkipped() throws IOException {
        File jar = makeUserdevJar("""
                {
                  "runs": {
                    "client": { "args": ["--foo"] },
                    "server": { "main": "net.neoforged.fml.startup.Server" }
                  }
                }
                """);

        Map<String, UserdevRunConfig> runs = obtain(jar);

        assertEquals(1, runs.size(), "the no-main entry is dropped: " + runs);
        assertTrue(runs.containsKey("server"));
        assertFalse(runs.containsKey("client"));
    }

    @Test
    void missingConfigJsonReturnsEmpty() throws IOException {
        File jar = makeUserdevJar(null);
        assertTrue(obtain(jar).isEmpty());
    }

    @Test
    void unsetParameterReturnsEmpty() {
        Project project = ProjectBuilder.builder().build();
        var provider = project.getProviders().of(
                LoaderUserdevRunsValueSource.class, spec -> {
                    // No userdev JAR set — same cold-start case as the
                    // libraries sibling test.
                });
        assertTrue(provider.get().isEmpty());
    }

    @Test
    void malformedJsonReturnsEmpty() throws IOException {
        File jar = makeUserdevJar("{not valid json{{");
        try {
            assertTrue(obtain(jar).isEmpty());
        } catch (RuntimeException expected) {
            // Either silent-empty or a clean throw is acceptable; the
            // catch keeps the test robust against parser-strictness changes.
        }
    }

    private File makeUserdevJar(String configJsonContent) throws IOException {
        File jar = new File(tempDir, "userdev.jar");
        try (OutputStream os = Files.newOutputStream(jar.toPath());
             JarOutputStream jos = new JarOutputStream(os)) {
            if (configJsonContent != null) {
                jos.putNextEntry(new JarEntry("config.json"));
                jos.write(configJsonContent.getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            } else {
                // Add a stub manifest so the JAR is well-formed.
                jos.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
                jos.write("Manifest-Version: 1.0\n\n".getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
        }
        return jar;
    }

    private Map<String, UserdevRunConfig> obtain(File jar) {
        Project project = ProjectBuilder.builder().build();
        var provider = project.getProviders().of(
                LoaderUserdevRunsValueSource.class,
                spec -> spec.parameters(p -> p.getUserdevJar().set(jar)));
        return provider.get();
    }
}
