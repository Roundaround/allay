package me.roundaround.allay.versions;

import com.sun.net.httpserver.HttpServer;
import org.gradle.api.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AL-010 half 2: per-source fetcher tests against a localhost HTTP
 * server seeded with fixture responses. The {@link VersionFetcher}
 * accepts a per-test {@link VersionFetcher.Endpoints} record, so each
 * test can point the five source URLs at its own fixture without any
 * shared mutable state.
 *
 * <p>Pattern lifted from {@code me.roundaround.allay.game.LocalHttpServer}
 * (used by Mojang-API tests for the same reason — hermetic, parallel-safe).
 */
class VersionFetcherTest {

    private HttpServer server;
    private String base;
    private final List<String> warnings = new ArrayList<>();
    private Logger logger;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        // Capture warnings into a list rather than spamming console.
        // Only .warn(String) is exercised — other Logger calls fall
        // back to a no-op via reflection (the proxy below).
        logger = (Logger) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class[]{Logger.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("warn") && args != null && args.length >= 1) {
                        warnings.add(String.valueOf(args[0]));
                    }
                    // Logger interface inherits a lot of methods; for
                    // primitives Java requires a non-null return.
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) return false;
                    if (ret.isPrimitive()) return 0;
                    return null;
                });
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private void route(String path, String body) {
        server.createContext(path, exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    private void routeStatus(String path, int status) {
        server.createContext(path, exchange -> {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
    }

    private VersionFetcher.Endpoints endpoints() {
        return new VersionFetcher.Endpoints(base, base, base, base, base);
    }

    // ---- per-source: Fabric loader ----

    @Test
    void fetchFabricLoaderLatestPicksFirstStableEntry() throws Exception {
        // Real meta API shape: array of {separator, build, maven,
        // version, stable}. Multiple non-stable entries before the
        // first stable — picker must skip them.
        route("/v2/versions/loader", """
                [
                  {"separator": ".", "build": 99, "maven": "net.fabricmc:fabric-loader:0.99.0-pre", "version": "0.99.0-pre", "stable": false},
                  {"separator": ".", "build": 19, "maven": "net.fabricmc:fabric-loader:0.19.0", "version": "0.19.0", "stable": true},
                  {"separator": ".", "build": 18, "maven": "net.fabricmc:fabric-loader:0.18.5", "version": "0.18.5", "stable": true}
                ]
                """);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        assertEquals("0.19.0", fetcher.fetchFabricLoaderLatest());
    }

    @Test
    void fetchFabricLoaderLatestReturnsNullWhenNoStableEntries() throws Exception {
        route("/v2/versions/loader", """
                [
                  {"version": "0.99.0-pre", "stable": false}
                ]
                """);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        assertNull(fetcher.fetchFabricLoaderLatest());
    }

    @Test
    void fetchFabricLoaderHandlesHttpErrorViaFetchAll() {
        routeStatus("/v2/versions/loader", 503);
        // Every other source missing too — fetchAll should yield an
        // all-null pairing and log warnings rather than throw.
        VersionFetcher fetcher = new VersionFetcher(endpoints());
        VersionDefaults.VersionPairing pairing = fetcher.fetchAll("26.1", logger);
        assertNull(pairing.loaders().fabric());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("fabric-loader")),
                "fabric-loader warning expected: " + warnings);
    }

    // ---- per-source: Fabric API ----

    @Test
    void fetchFabricApiLatestFiltersByMcSuffixAndPicksHighestSemver() throws Exception {
        // Mix of versions for different MC versions; only exact +26.1
        // entries should be candidates (not +26.1.2). 0.105.0 > 0.100.0
        // by leading-numeric comparison.
        route("/net/fabricmc/fabric-api/fabric-api/maven-metadata.xml", """
                <metadata>
                  <groupId>net.fabricmc.fabric-api</groupId>
                  <artifactId>fabric-api</artifactId>
                  <versioning>
                    <versions>
                      <version>0.90.0+26.0</version>
                      <version>0.100.0+26.1</version>
                      <version>0.105.0+26.1</version>
                      <version>0.148.0+26.1.2</version>
                      <version>0.149.0+27.0</version>
                    </versions>
                  </versioning>
                </metadata>
                """);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        assertEquals("0.105.0+26.1", fetcher.fetchFabricApiLatest("26.1"));
    }

    @Test
    void fetchFabricApiLatestReturnsNullWhenNoVersionMatchesMc() throws Exception {
        route("/net/fabricmc/fabric-api/fabric-api/maven-metadata.xml", """
                <metadata><versioning><versions>
                  <version>0.90.0+25.0</version>
                  <version>0.91.0+25.1</version>
                </versions></versioning></metadata>
                """);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        assertNull(fetcher.fetchFabricApiLatest("26.1"));
    }

    // ---- per-source: ModMenu (MC-aware via Modrinth game_versions) ----

    @Test
    void fetchModMenuLatestPicksHighestVersionTargetingTheRequestedMc() throws Exception {
        // The real bug scenario: 19.x and 20.x are newer but target
        // 26.2; only 18.x targets 26.1. The MC-aware pick must skip the
        // higher-but-incompatible builds and land on the highest 26.1
        // build (18.0.0-beta.1 > 18.0.0-alpha.8 by the comparator).
        route("/project/modmenu/version", """
                [
                  {"version_number": "20.0.0-alpha.1", "loaders": ["fabric", "quilt"], "game_versions": ["26.2-pre-2"]},
                  {"version_number": "19.0.0-alpha.1", "loaders": ["fabric", "quilt"], "game_versions": ["26.2-snapshot-6"]},
                  {"version_number": "18.0.0-beta.1", "loaders": ["fabric", "quilt"], "game_versions": ["26.1", "26.1.1", "26.1.2"]},
                  {"version_number": "18.0.0-alpha.8", "loaders": ["fabric", "quilt"], "game_versions": ["26.1", "26.1.1", "26.1.2"]},
                  {"version_number": "17.0.0", "loaders": ["fabric", "quilt"], "game_versions": ["1.21.11"]}
                ]
                """);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        assertEquals("18.0.0-beta.1", fetcher.fetchModMenuLatest("26.1"));
    }

    @Test
    void fetchModMenuLatestMatchesAPatchMcVersionExactly() throws Exception {
        route("/project/modmenu/version", """
                [
                  {"version_number": "18.0.0-beta.1", "loaders": ["fabric"], "game_versions": ["26.1", "26.1.1", "26.1.2"]},
                  {"version_number": "18.0.0-alpha.6", "loaders": ["fabric"], "game_versions": ["26.1-pre-2"]}
                ]
                """);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        assertEquals("18.0.0-beta.1", fetcher.fetchModMenuLatest("26.1.2"));
    }

    @Test
    void fetchModMenuLatestSkipsNonFabricBuilds() throws Exception {
        // A quilt-only entry listing the target MC must not be picked.
        route("/project/modmenu/version", """
                [
                  {"version_number": "18.0.0-beta.1", "loaders": ["fabric"], "game_versions": ["26.1"]},
                  {"version_number": "18.5.0-quilt.1", "loaders": ["quilt"], "game_versions": ["26.1"]}
                ]
                """);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        assertEquals("18.0.0-beta.1", fetcher.fetchModMenuLatest("26.1"));
    }

    @Test
    void fetchModMenuLatestReturnsNullWhenNoBuildTargetsTheMc() throws Exception {
        // Only 26.2 builds present; a 26.1 consumer gets null (which the
        // resolver turns into an actionable error rather than a wrong pin).
        route("/project/modmenu/version", """
                [
                  {"version_number": "20.0.0-alpha.1", "loaders": ["fabric"], "game_versions": ["26.2-pre-2"]},
                  {"version_number": "19.0.0-alpha.1", "loaders": ["fabric"], "game_versions": ["26.2-snapshot-6"]}
                ]
                """);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        assertNull(fetcher.fetchModMenuLatest("26.1"));
    }

    @Test
    void fetchModMenuLatestReturnsNullForEmptyVersionList() throws Exception {
        route("/project/modmenu/version", "[]");

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        assertNull(fetcher.fetchModMenuLatest("26.1"));
    }

    // ---- per-source: NeoForge ----

    @Test
    void fetchNeoForgeLatestFiltersByMcPrefix() throws Exception {
        route("/net/neoforged/neoforge/maven-metadata.xml", """
                <metadata><versioning><versions>
                  <version>25.0.0.10-beta</version>
                  <version>26.1.0.36-beta</version>
                  <version>26.1.0.41-beta</version>
                  <version>26.1.1.15-beta</version>
                  <version>26.1.2.36-beta</version>
                  <version>26.1.2.41-beta</version>
                  <version>27.0.0.5-beta</version>
                </versions></versioning></metadata>
                """);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        assertEquals("26.1.0.41-beta", fetcher.fetchNeoForgeLatest("26.1"));
    }

    // ---- per-source: Forge ----

    @Test
    void fetchForgeLatestStripsTheMcPrefix() throws Exception {
        // Forge encodes the MC version as the leading {mcVersion}-
        // component; the loaderProfile prefixes it back automatically,
        // so the curated table stores the bare post-`-` value.
        route("/net/minecraftforge/forge/maven-metadata.xml", """
                <metadata><versioning><versions>
                  <version>25.0-60.0.0</version>
                  <version>26.1-62.0.5</version>
                  <version>26.1-62.0.9</version>
                  <version>27.0-65.0.0</version>
                </versions></versioning></metadata>
                """);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        assertEquals("62.0.9", fetcher.fetchForgeLatest("26.1"));
    }

    @Test
    void fetchForgeLatestReturnsNullWhenNoVersionMatchesMc() throws Exception {
        route("/net/minecraftforge/forge/maven-metadata.xml", """
                <metadata><versioning><versions>
                  <version>25.0-60.0.0</version>
                </versions></versioning></metadata>
                """);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        assertNull(fetcher.fetchForgeLatest("26.1"));
    }

    // ---- fetchAll end-to-end ----

    @Test
    void fetchAllReturnsAllFiveValuesWhenSourcesCoverThem() {
        route("/v2/versions/loader", """
                [{"version": "0.19.0", "stable": true}]
                """);
        route("/net/fabricmc/fabric-api/fabric-api/maven-metadata.xml", """
                <metadata><versioning><versions>
                  <version>0.148.0+26.1</version>
                </versions></versioning></metadata>
                """);
        route("/project/modmenu/version", """
                [
                  {"version_number": "20.0.0-alpha.1", "loaders": ["fabric"], "game_versions": ["26.2-pre-2"]},
                  {"version_number": "18.0.0-alpha.8", "loaders": ["fabric"], "game_versions": ["26.1"]}
                ]
                """);
        route("/net/neoforged/neoforge/maven-metadata.xml", """
                <metadata><versioning><versions>
                  <version>26.1.0.41-beta</version>
                </versions></versioning></metadata>
                """);
        route("/net/minecraftforge/forge/maven-metadata.xml", """
                <metadata><versioning><versions>
                  <version>26.1-62.0.9</version>
                </versions></versioning></metadata>
                """);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        VersionDefaults.VersionPairing p = fetcher.fetchAll("26.1", logger);

        assertNotNull(p);
        assertEquals("0.19.0", p.loaders().fabric());
        assertEquals("26.1.0.41-beta", p.loaders().neoforge());
        assertEquals("62.0.9", p.loaders().forge());
        assertEquals("0.148.0+26.1", p.fabricApi());
        // 20.0.0-alpha.1 is newer but targets 26.2; the MC-aware pick lands on 18.x.
        assertEquals("18.0.0-alpha.8", p.modMenu());
        assertTrue(warnings.isEmpty(), "No warnings on a clean fetch: " + warnings);
    }

    @Test
    void fetchAllPartialFailureLeavesPerFieldNullsAndLogsWarnings() {
        // Two sources up, three down. Result: two non-null fields,
        // three nulls, three warnings.
        route("/v2/versions/loader", """
                [{"version": "0.19.0", "stable": true}]
                """);
        route("/project/modmenu/version", """
                [{"version_number": "18.0.0", "loaders": ["fabric"], "game_versions": ["26.1"]}]
                """);
        routeStatus("/net/fabricmc/fabric-api/fabric-api/maven-metadata.xml", 502);
        routeStatus("/net/neoforged/neoforge/maven-metadata.xml", 502);
        routeStatus("/net/minecraftforge/forge/maven-metadata.xml", 502);

        VersionFetcher fetcher = new VersionFetcher(endpoints());
        VersionDefaults.VersionPairing p = fetcher.fetchAll("26.1", logger);

        assertEquals("0.19.0", p.loaders().fabric());
        assertNull(p.loaders().neoforge());
        assertNull(p.loaders().forge());
        assertNull(p.fabricApi());
        assertEquals("18.0.0", p.modMenu());
        assertEquals(3, warnings.size(), "Three sources failed: " + warnings);
    }

    // ---- pure-function: maven-metadata parser ----

    @Test
    void readMavenMetadataVersionsExtractsVersionElements() throws Exception {
        List<String> versions = VersionFetcher.readMavenMetadataVersions("""
                <metadata>
                  <groupId>net.example</groupId>
                  <versioning>
                    <versions>
                      <version>1.0.0</version>
                      <version>2.0.0</version>
                      <version>1.5.0-beta</version>
                    </versions>
                  </versioning>
                </metadata>
                """);
        assertEquals(List.of("1.0.0", "2.0.0", "1.5.0-beta"), versions);
    }

    @Test
    void readMavenMetadataVersionsRefusesDoctype() {
        // XXE-hardening regression — the parser must refuse external
        // DTDs / entities, even though the upstream mavens publish
        // plain metadata.xml.
        String xxe = """
                <!DOCTYPE foo SYSTEM "file:///etc/passwd">
                <metadata><versioning><versions>
                  <version>1.0.0</version>
                </versions></versioning></metadata>
                """;
        assertTrue(
                org.junit.jupiter.api.Assertions.assertThrows(IOException.class,
                        () -> VersionFetcher.readMavenMetadataVersions(xxe))
                        .getMessage().toLowerCase().contains("doctype"),
                "doctype is disallowed by configuration");
    }

    // ---- pure-function: comparator ----

    @Test
    void compareVersionStringsOrdersByLeadingNumericComponents() {
        // 0.18.5 < 0.100.0 — leading-numeric comparison, not lex.
        assertTrue(VersionFetcher.compareVersionStrings("0.18.5", "0.100.0") < 0);
        // 26.1.2.36-beta < 26.1.2.41-beta — numeric on the 4th component.
        assertTrue(VersionFetcher.compareVersionStrings("26.1.2.36-beta", "26.1.2.41-beta") < 0);
        // 26.1-62.0.5 < 26.1-62.0.9 — Forge shape.
        assertTrue(VersionFetcher.compareVersionStrings("26.1-62.0.5", "26.1-62.0.9") < 0);
        // 18.0.0-alpha.7 < 18.0.0-alpha.8 — same leading semver, alpha
        // suffix differs by trailing numeric.
        assertTrue(VersionFetcher.compareVersionStrings("18.0.0-alpha.7", "18.0.0-alpha.8") < 0);
    }
}
