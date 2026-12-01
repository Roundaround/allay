package me.roundaround.allay;

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarOutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code -Pallay.mcp} arms trove-gametest's MCP bridge in dev client runs. The
 * run tasks really execute, but against a probe main class (compiled here) that
 * prints the {@code trove.*} system properties it was launched with and the
 * contents of {@code run/mods/} — so staging, the argument contract, and
 * configuration-cache reuse are all observed end to end without Minecraft.
 */
class McpBridgeFunctionalTest {

    private static final String MC_VERSION = "26.1";
    private static final Pattern PROBE_LINE = Pattern.compile("^PROBE\\[(\\w+)] ([^=]+)=(.*)$");

    @TempDir
    File projectDir;

    @Test
    void armedRunClientStagesHarnessAndPassesBridgeArgs() throws IOException {
        writeFixture("");

        String first = run("runClient", "-Pallay.mcp", "-Pallay.gametest.tests=SecondTest",
                "--configuration-cache", "--warning-mode=fail");
        assertArmedRunClient(first);
        assertTrue(first.contains("MCP bridge armed on http://127.0.0.1:25587/mcp"), first);

        String second = run("runClient", "-Pallay.mcp", "-Pallay.gametest.tests=SecondTest",
                "--configuration-cache", "--warning-mode=fail");
        assertTrue(second.contains("Reusing configuration cache"), second);
        assertArmedRunClient(second);
    }

    private void assertArmedRunClient(String out) throws IOException {
        Map<String, String> probe = probe(out, "runClient");
        assertEquals("true", probe.get("trove.mcp.enabled"));
        assertEquals("25587", probe.get("trove.mcp.port"));
        assertSamePath(new File(projectDir, "run/.trove-mcp"), probe.get("trove.mcp.dir"));
        assertSamePath(new File(probe.get("probe.gradleUserHome"), "caches/allay/mcp/token"),
                probe.get("trove.mcp.tokenFile"));
        assertEquals("false", probe.get("trove.mcp.allowRemoteServers"));
        assertEquals("com.example.FirstTest,com.example.SecondTest", probe.get("trove.mcp.tests"),
                "@Disabled honoured, -Pallay.gametest.tests ignored");
        assertEquals("null", probe.get("trove.gametest.run"), "the test runner never starts");
        assertEquals("null", probe.get("trove.gametest.tests"));
        assertTrue(probe.get("trove.gametest.goldenDirs").contains("goldens"), probe.toString());
        assertEquals("fabric", probe.get("trove.gametest.loader"));
        assertTrue(hasGameTestJar(probe), "harness staged: " + probe.get("mods"));
    }

    @Test
    void withoutTheFlagNothingChanges() throws IOException {
        writeFixture("");

        String armedDryRun = run("runClient", "-Pallay.mcp", "--dry-run");
        assertTrue(armedDryRun.contains(":gametestShadowJar"), armedDryRun);
        assertTrue(armedDryRun.contains(":scanGameTests"), armedDryRun);
        String plainDryRun = run("runClient", "--dry-run");
        assertFalse(plainDryRun.contains(":gametestShadowJar"), plainDryRun);
        assertFalse(plainDryRun.contains(":scanGameTests"), plainDryRun);

        assertTrue(hasGameTestJar(probe(run("runClient", "-Pallay.mcp"), "runClient")));
        String plain = run("runClient");
        Map<String, String> probe = probe(plain, "runClient");
        assertEquals("null", probe.get("trove.mcp.enabled"));
        assertFalse(hasGameTestJar(probe), "plain run unstages the harness again: " + probe.get("mods"));
        assertTrue(probe.get("mods").endsWith(".jar"), "consumer jar still staged: " + probe.get("mods"));
        assertFalse(plain.contains("MCP bridge armed"), plain);
    }

    @Test
    void noModVariantsNeverArm() throws IOException {
        writeFixture("");
        run("runClient", "-Pallay.mcp");

        String out = run("runClientNoMod", "runClientNoModAuthenticated", "-Pallay.mcp");
        for (String task : List.of("runClientNoMod", "runClientNoModAuthenticated")) {
            Map<String, String> probe = probe(out, task);
            assertEquals("null", probe.get("trove.mcp.enabled"), task);
            assertEquals("", probe.get("mods"), task + " leaves run/mods empty");
        }
    }

    @Test
    void authenticatedRunWarnsWhenRemoteServersAllowed() throws IOException {
        writeFixture("""
                allay {
                    gametest {
                        mcp {
                            port.set(0)
                            allowRemoteServers.set(true)
                        }
                    }
                }
                """);

        String out = run("runClient", "runClientAuthenticated", "-Pallay.mcp");
        Map<String, String> probe = probe(out, "runClientAuthenticated");
        assertEquals("true", probe.get("trove.mcp.enabled"));
        assertEquals("0", probe.get("trove.mcp.port"));
        assertEquals("true", probe.get("trove.mcp.allowRemoteServers"));
        assertTrue(hasGameTestJar(probe), probe.get("mods"));
        assertTrue(out.contains("[allay] runClientAuthenticated: gametest.mcp.allowRemoteServers is on"), out);
        assertFalse(out.contains("[allay] runClient: gametest.mcp.allowRemoteServers is on"), out);
        assertTrue(out.contains("MCP bridge armed on a free port"), out);
    }

    @Test
    void runClientGameTestsArmsOnTopOfItsOwnArgs() throws IOException {
        writeFixture("""
                afterEvaluate {
                    tasks.register("printGameTestArgs") {
                        val rc = tasks.named<JavaExec>("runClientGameTests")
                        doLast {
                            val args = rc.get().jvmArgumentProviders
                                .filter { it::class.simpleName in setOf("GameTestJvmArgs", "McpJvmArgs") }
                                .flatMap { it.asArguments() }
                            println("GT_ARGS: " + args)
                        }
                    }
                }
                """);

        String armed = run("printGameTestArgs", "-Pallay.mcp");
        String armedArgs = line(armed, "GT_ARGS: ");
        assertTrue(armedArgs.contains("-Dtrove.gametest.run=true"), armedArgs);
        assertTrue(armedArgs.contains("-Dtrove.mcp.enabled=true"), armedArgs);
        assertEquals(1, armedArgs.split("-Dtrove.gametest.goldenDirs=", -1).length - 1,
                "screenshot args not duplicated: " + armedArgs);

        String plainArgs = line(run("printGameTestArgs"), "GT_ARGS: ");
        assertTrue(plainArgs.contains("-Dtrove.gametest.run=true"), plainArgs);
        assertFalse(plainArgs.contains("trove.mcp"), plainArgs);
    }

    @Test
    void libraryModeIgnoresTheFlag() throws IOException {
        writeFixture("""
                allay {
                    libraryMode()
                }
                """);

        Map<String, String> probe = probe(run("runClient", "-Pallay.mcp"), "runClient");
        assertEquals("null", probe.get("trove.mcp.enabled"));
        assertFalse(hasGameTestJar(probe), probe.get("mods"));
    }

    @Test
    void disabledGameTestsIgnoreTheFlag() throws IOException {
        writeFixture("""
                allay {
                    gametest {
                        enabled.set(false)
                    }
                }
                """);

        String out = run("runClient", "-Pallay.mcp");
        Map<String, String> probe = probe(out, "runClient");
        assertEquals("null", probe.get("trove.mcp.enabled"));
        assertFalse(hasGameTestJar(probe), probe.get("mods"));
        assertTrue(out.contains("-Pallay.mcp ignored"), out);
    }

    private static boolean hasGameTestJar(Map<String, String> probe) {
        return Arrays.stream(probe.get("mods").split(",")).anyMatch(n -> n.endsWith("-gametest.jar"));
    }

    private static void assertSamePath(File expected, String actual) throws IOException {
        assertNotNull(actual);
        assertEquals(expected.getCanonicalPath(), new File(actual).getCanonicalPath());
    }

    private static Map<String, String> probe(String output, String task) {
        Map<String, String> values = new HashMap<>();
        output.lines().forEach(line -> {
            Matcher m = PROBE_LINE.matcher(line.strip());
            if (m.matches() && m.group(1).equals(task)) {
                values.put(m.group(2), m.group(3));
            }
        });
        assertFalse(values.isEmpty(), task + " ran the probe: " + output);
        return values;
    }

    private static String line(String output, String prefix) {
        return output.lines().filter(l -> l.startsWith(prefix)).findFirst()
                .orElseThrow(() -> new AssertionError("no " + prefix + "line in: " + output));
    }

    private String run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build()
                .getOutput();
    }

    private void writeFixture(String extraScript) throws IOException {
        writeFile("settings.gradle.kts", "rootProject.name = \"mcp-bridge-test\"\n");
        writeFile("gradle.properties", """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=%s
                loader_version=0.16.0
                """.formatted(MC_VERSION));
        writeFile("build.gradle.kts", """
                plugins {
                    id("me.roundaround.allay")
                }

                listOf("compileJava", "compileApiJava", "processResources",
                       "processAnnotations", "populateModResources",
                       "generateConstants", "generateBundleInfo", "scanGameTests").forEach { name ->
                    tasks.findByName(name)?.enabled = false
                }
                val provisioningPrefixes = listOf(
                    "fetch", "merge", "extract", "resolveGameLibraries",
                    "genGameSources", "genPatchedGameSources", "linemapGameJar",
                    "linkGameSources", "patchGameJar", "applyLoaderPatches",
                    "applyNeoFormPatches", "installProductionLoader", "parseLaunchProfile",
                    "parseServerArgs")
                tasks.configureEach {
                    if (provisioningPrefixes.any { name.startsWith(it) }) {
                        enabled = false
                    }
                }

                // Launch the probe instead of Minecraft; the providers cleared here
                // read the (never produced) launch profile.
                val gradleHome = gradle.gradleUserHomeDir.absolutePath
                listOf("runClient", "runClientAuthenticated", "runClientNoMod",
                       "runClientNoModAuthenticated").forEach { run ->
                    tasks.named<JavaExec>(run) {
                        mainClass.set("McpProbe")
                        classpath = files("probe")
                        jvmArgumentProviders.clear()
                        argumentProviders.clear()
                        jvmArgs("-Dprobe.task=" + run, "-Dprobe.gradleUserHome=" + gradleHome)
                    }
                }

                """ + extraScript);
        writeFile("build/allay/gametest/tests.json", """
                {"clientGameTests":["com.example.FirstTest","com.example.SecondTest","com.example.DisabledTest"],
                 "serverGameTests":["com.example.ServerTest"],"integrationGameTests":[],
                 "onlyGameTests":[],"disabledGameTests":["com.example.DisabledTest"]}
                """);
        seedPatchedGameArtifact();
        compileProbe();
    }

    private void compileProbe() throws IOException {
        File src = new File(projectDir, "probe-src/McpProbe.java");
        writeFile("probe-src/McpProbe.java", """
                import java.io.File;
                import java.util.Arrays;

                public class McpProbe {
                    public static void main(String[] args) {
                        String task = System.getProperty("probe.task");
                        String[] keys = {"trove.mcp.enabled", "trove.mcp.port", "trove.mcp.dir",
                                "trove.mcp.tokenFile", "trove.mcp.allowRemoteServers", "trove.mcp.tests",
                                "trove.gametest.run", "trove.gametest.tests", "trove.gametest.goldenDirs",
                                "trove.gametest.loader", "probe.gradleUserHome"};
                        for (String key : keys) {
                            System.out.println("PROBE[" + task + "] " + key + "=" + System.getProperty(key));
                        }
                        String[] mods = new File("mods").list();
                        if (mods == null) {
                            mods = new String[0];
                        }
                        Arrays.sort(mods);
                        System.out.println("PROBE[" + task + "] mods=" + String.join(",", mods));
                    }
                }
                """);
        File out = new File(projectDir, "probe");
        Files.createDirectories(out.toPath());
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        int status = javac.run(null, null, null,
                "--release", "17", "-d", out.getAbsolutePath(), src.getAbsolutePath());
        assertEquals(0, status, "probe compiles");
    }

    /** See {@code ConfigurationCacheRegressionFunctionalTest#seedPatchedGameArtifact}. */
    private void seedPatchedGameArtifact() throws IOException {
        File artifactDir = new File(projectDir,
                ".gradle/allay/game/repo/allay/minecraft/patched-client-fabric/" + MC_VERSION);
        Files.createDirectories(artifactDir.toPath());
        try (OutputStream out = Files.newOutputStream(
                new File(artifactDir, "patched-client-fabric-" + MC_VERSION + ".jar").toPath());
             JarOutputStream jarOut = new JarOutputStream(out)) {
            jarOut.setComment("allay stub patched-client");
        }
        Files.writeString(new File(artifactDir, "patched-client-fabric-" + MC_VERSION + ".pom").toPath(), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>allay.minecraft</groupId>
                  <artifactId>patched-client-fabric</artifactId>
                  <version>%s</version>
                </project>
                """.formatted(MC_VERSION));
    }

    private void writeFile(String path, String content) throws IOException {
        File file = new File(projectDir, path);
        Files.createDirectories(file.getParentFile().toPath());
        Files.writeString(file.toPath(), content);
    }
}
