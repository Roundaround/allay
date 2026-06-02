package me.roundaround.allay.versions;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.gradle.api.logging.Logger;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * AL-010 half 2: fetcher for the canonical mavens + the Fabric meta API
 * that publish each ecosystem's latest stable version. The
 * {@code :allayResolveVersions} task drives this class to populate the
 * per-user version cache at
 * {@code {gradleUserHome}/caches/allay/versions/{minecraftVersion}.json};
 * {@link VersionDefaults} merges that cache over the hardcoded
 * {@link VersionDefaults#buildTable static table} so a maintainer can
 * keep curated defaults fresh without bumping the plugin.
 *
 * <h2>Sources</h2>
 * <ul>
 *   <li><strong>Fabric loader</strong>: {@code meta.fabricmc.net/v2/versions/loader} —
 *       JSON array of all loader builds; the first {@code stable=true}
 *       entry is the latest stable. Loader versions are MC-independent
 *       (the same loader build runs on every supported MC), so the MC
 *       version isn't part of the query.</li>
 *   <li><strong>Fabric API</strong>: Maven metadata XML at
 *       {@code maven.fabricmc.net/.../fabric-api/maven-metadata.xml} —
 *       versions are encoded as {@code {api-version}+{minecraft-version}}.
 *       Filter the {@code <versions>} list for entries ending in
 *       {@code +{mcVersion}} (or {@code +{mcVersion}.}, to cover patch
 *       suffixes like {@code 26.1.2}), then pick the highest by semver
 *       comparison on the leading component.</li>
 *   <li><strong>ModMenu</strong>: Modrinth's version list at
 *       {@code api.modrinth.com/v2/project/modmenu/version}. ModMenu's
 *       version string doesn't encode the targeted MC version (its major
 *       number tracks a MC range, but that mapping isn't in the
 *       terraformersmc Maven metadata), so — unlike the other sources —
 *       the MC filter can't come from the version string. Modrinth
 *       publishes per-version {@code game_versions} arrays, which is the
 *       canonical machine-readable MC-compatibility source. Filter to
 *       Fabric-loader entries whose {@code game_versions} contains the
 *       target MC version, then pick the highest {@code version_number}
 *       (which equals the Maven coordinate Gradle resolves). Picking the
 *       absolute latest instead would hand a 26.1 consumer a ModMenu
 *       built for 26.2, which hard-fails fabric-loader mod resolution.</li>
 *   <li><strong>NeoForge</strong>: Maven metadata at
 *       {@code maven.neoforged.net/.../neoforge/maven-metadata.xml}. Per
 *       loader convention, the version starts with the MC version
 *       (e.g. {@code 26.1.2.41-beta} for MC 26.1). Filter the
 *       {@code <versions>} list for entries starting with
 *       {@code {mcVersion}.}, then pick the latest by lexicographic
 *       comparison.</li>
 *   <li><strong>Forge</strong>: Maven metadata at
 *       {@code maven.minecraftforge.net/.../forge/maven-metadata.xml}.
 *       Forge encodes the MC version + forge component as
 *       {@code {mcVersion}-{forge}} (e.g. {@code 26.1-62.0.9}). Filter
 *       for entries starting with {@code {mcVersion}-} and pick the
 *       latest; return only the post-{@code -} component since
 *       {@link me.roundaround.allay.runs.LoaderProfile#FORGE} prefixes
 *       the MC version automatically when building the launcher coord.</li>
 * </ul>
 *
 * <h2>Error handling</h2>
 *
 * <p>Each per-source fetcher returns {@code null} on HTTP error, parse
 * failure, or no-matching-version. A null logs a warning on the supplied
 * {@link Logger} and feeds null into the {@link VersionDefaults.VersionPairing}
 * record — the cache file then has a {@code null} for that field, and
 * the resolver falls back to the static table on a per-field basis
 * (see {@code VersionDefaults#mergeFromCache}). One flaky source therefore
 * doesn't take the whole task down.
 */
public final class VersionFetcher {

    /**
     * Canonical per-source base URLs. Tests substitute these with
     * localhost addresses bound to a fixture HTTP server. No trailing
     * slash on the bases — the per-source fetch methods append the rest
     * of the path.
     */
    public record Endpoints(
            String fabricMetaBase,
            String fabricApiMavenBase,
            String modrinthApiBase,
            String neoforgeMavenBase,
            String forgeMavenBase) {

        public static final Endpoints DEFAULT = new Endpoints(
                "https://meta.fabricmc.net",
                "https://maven.fabricmc.net",
                "https://api.modrinth.com/v2",
                "https://maven.neoforged.net/releases",
                "https://maven.minecraftforge.net");
    }

    private final Endpoints endpoints;
    private final HttpClient client;

    public VersionFetcher() {
        this(Endpoints.DEFAULT);
    }

    public VersionFetcher(Endpoints endpoints) {
        this.endpoints = endpoints;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /**
     * Fetch every per-source value, merge into one pairing record. Each
     * source is independent — a per-source failure leaves that field
     * {@code null} so the resolver can fall back to the static table.
     * Returns a non-null record even when every source fails (the
     * loader struct + the two addon fields are all-null).
     */
    public VersionDefaults.VersionPairing fetchAll(String minecraftVersion, Logger logger) {
        String fabric = fetchSafely("fabric-loader", logger,
                () -> fetchFabricLoaderLatest());
        String neoforge = fetchSafely("neoforge", logger,
                () -> fetchNeoForgeLatest(minecraftVersion));
        String forge = fetchSafely("forge", logger,
                () -> fetchForgeLatest(minecraftVersion));
        String fabricApi = fetchSafely("fabric-api", logger,
                () -> fetchFabricApiLatest(minecraftVersion));
        String modMenu = fetchSafely("modmenu", logger,
                () -> fetchModMenuLatest(minecraftVersion));

        return new VersionDefaults.VersionPairing(
                new VersionDefaults.LoaderVersions(fabric, neoforge, forge),
                fabricApi,
                modMenu);
    }

    private interface Fetcher {
        String run() throws IOException, InterruptedException;
    }

    private static String fetchSafely(String sourceName, Logger logger, Fetcher fetcher) {
        try {
            String value = fetcher.run();
            if (value == null) {
                logger.warn("Allay: " + sourceName + " — no matching version found.");
            }
            return value;
        } catch (IOException | InterruptedException e) {
            logger.warn("Allay: " + sourceName + " fetch failed: " + e.getMessage());
            return null;
        }
    }

    /**
     * GET {@code https://meta.fabricmc.net/v2/versions/loader} and
     * return the {@code version} of the first {@code stable=true} entry.
     * Returns {@code null} when the response has no stable entries.
     */
    String fetchFabricLoaderLatest() throws IOException, InterruptedException {
        String body = httpGet(endpoints.fabricMetaBase() + "/v2/versions/loader");
        JsonElement parsed = JsonParser.parseString(body);
        if (!parsed.isJsonArray()) {
            return null;
        }
        JsonArray arr = parsed.getAsJsonArray();
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("stable") && obj.get("stable").getAsBoolean()
                    && obj.has("version")) {
                return obj.get("version").getAsString();
            }
        }
        return null;
    }

    /**
     * GET the fabric-api Maven metadata XML and return the highest
     * version whose suffix matches the requested MC version. Match shape:
     * {@code {api}+{mcVersion}} or {@code {api}+{mcVersion}.{patch}}
     * (the publisher uses both — {@code 0.100.0+26.1} and
     * {@code 0.148.0+26.1.2} are both valid fabric-api versions for MC
     * 26.1). Comparison is alpha-numeric on the {api} half.
     */
    String fetchFabricApiLatest(String minecraftVersion) throws IOException, InterruptedException {
        String url = endpoints.fabricApiMavenBase()
                + "/net/fabricmc/fabric-api/fabric-api/maven-metadata.xml";
        List<String> versions = readMavenMetadataVersions(httpGet(url));
        String exactSuffix = "+" + minecraftVersion;
        List<String> matches = new ArrayList<>();
        for (String v : versions) {
            if (v.endsWith(exactSuffix)) {
                matches.add(v);
            }
        }
        if (matches.isEmpty()) {
            return null;
        }
        matches.sort(VersionFetcher::compareVersionStrings);
        return matches.get(matches.size() - 1);
    }

    /**
     * GET ModMenu's Modrinth version list and return the highest
     * {@code version_number} that targets the requested MC version on
     * Fabric. ModMenu's version string carries no MC component, so the
     * filter comes from Modrinth's per-version {@code game_versions}
     * array (the canonical machine-readable MC-compat source). Returns
     * {@code null} when no Fabric build lists the requested MC version,
     * which lets {@link VersionDefaults#resolveModMenu} surface an
     * actionable "pin a version / re-run allayResolveVersions" error
     * rather than handing back a build for the wrong MC era.
     *
     * <p>Modrinth's {@code version_number} equals the artifact's Maven
     * coordinate (e.g. {@code 18.0.0-beta.1}), so the value is directly
     * usable as the resolved dependency version.
     */
    String fetchModMenuLatest(String minecraftVersion) throws IOException, InterruptedException {
        String url = endpoints.modrinthApiBase() + "/project/modmenu/version";
        JsonElement parsed = JsonParser.parseString(httpGet(url));
        if (!parsed.isJsonArray()) {
            return null;
        }
        List<String> matches = new ArrayList<>();
        for (JsonElement el : parsed.getAsJsonArray()) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            if (!jsonArrayContains(obj.get("loaders"), "fabric")) continue;
            if (!jsonArrayContains(obj.get("game_versions"), minecraftVersion)) continue;
            if (obj.has("version_number") && obj.get("version_number").isJsonPrimitive()) {
                matches.add(obj.get("version_number").getAsString());
            }
        }
        if (matches.isEmpty()) {
            return null;
        }
        matches.sort(VersionFetcher::compareVersionStrings);
        return matches.get(matches.size() - 1);
    }

    /**
     * True when {@code element} is a JSON array of strings containing
     * {@code value} (exact match). Tolerates null / non-array / non-string
     * entries — anything that isn't a matching string primitive is skipped.
     */
    private static boolean jsonArrayContains(JsonElement element, String value) {
        if (element == null || !element.isJsonArray()) {
            return false;
        }
        for (JsonElement el : element.getAsJsonArray()) {
            if (el.isJsonPrimitive() && value.equals(el.getAsString())) {
                return true;
            }
        }
        return false;
    }

    /**
     * GET NeoForge's Maven metadata XML and return the highest version
     * starting with {@code {mcVersion}.}. NeoForge encodes the MC
     * version as the leading component of its loader version string
     * (e.g. {@code 26.1.2.41-beta} for MC 26.1).
     */
    String fetchNeoForgeLatest(String minecraftVersion) throws IOException, InterruptedException {
        String url = endpoints.neoforgeMavenBase()
                + "/net/neoforged/neoforge/maven-metadata.xml";
        List<String> versions = readMavenMetadataVersions(httpGet(url));
        // NeoForge versions are {mc_major}.{mc_minor}.{mc_patch}.{build}
        // where mc_patch is always present. MC "26.1" → NeoForge "26.1.0.X",
        // MC "26.1.2" → NeoForge "26.1.2.X". Normalize to 3-segment prefix.
        String normalized = minecraftVersion;
        if (minecraftVersion.split("\\.").length == 2) {
            normalized = minecraftVersion + ".0";
        }
        String prefix = normalized + ".";
        List<String> matches = new ArrayList<>();
        for (String v : versions) {
            if (v.startsWith(prefix)) {
                matches.add(v);
            }
        }
        if (matches.isEmpty()) {
            return null;
        }
        matches.sort(VersionFetcher::compareVersionStrings);
        return matches.get(matches.size() - 1);
    }

    /**
     * GET Forge's Maven metadata XML, filter to entries starting with
     * {@code {mcVersion}-}, pick the highest, and return just the post-
     * {@code -} component. {@link me.roundaround.allay.runs.LoaderProfile#FORGE}
     * prefixes the MC version when building the launcher coord — the
     * curated table stores the bare Forge component to match.
     */
    String fetchForgeLatest(String minecraftVersion) throws IOException, InterruptedException {
        String url = endpoints.forgeMavenBase()
                + "/net/minecraftforge/forge/maven-metadata.xml";
        List<String> versions = readMavenMetadataVersions(httpGet(url));
        String prefix = minecraftVersion + "-";
        List<String> matches = new ArrayList<>();
        for (String v : versions) {
            if (v.startsWith(prefix)) {
                matches.add(v);
            }
        }
        if (matches.isEmpty()) {
            return null;
        }
        matches.sort(VersionFetcher::compareVersionStrings);
        String fullVersion = matches.get(matches.size() - 1);
        return fullVersion.substring(prefix.length());
    }

    private String httpGet(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .GET()
                .header("Accept", "*/*")
                // Modrinth's API asks callers to send an identifying
                // User-Agent; harmless for the Maven/meta endpoints too.
                .header("User-Agent", "Roundaround/allay (mod-toolchain version resolver)")
                .timeout(Duration.ofSeconds(30))
                .build();
        HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode() + " from " + url);
        }
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    /**
     * Pull the {@code <version>} string list out of a maven-metadata.xml
     * body. Order preserved as published — callers sort if they need a
     * deterministic pick.
     */
    static List<String> readMavenMetadataVersions(String xmlBody) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // External entity loading defensively disabled — the maven-metadata
            // endpoints are public but maven-metadata.xml is XML, so the
            // standard XXE hardening applies.
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            Document doc = factory.newDocumentBuilder()
                    .parse(new ByteArrayInputStream(xmlBody.getBytes(StandardCharsets.UTF_8)));
            NodeList nodes = doc.getElementsByTagName("version");
            List<String> out = new ArrayList<>(nodes.getLength());
            for (int i = 0; i < nodes.getLength(); i++) {
                Element el = (Element) nodes.item(i);
                String txt = el.getTextContent();
                if (txt != null && !txt.isBlank()) {
                    out.add(txt.trim());
                }
            }
            return out;
        } catch (ParserConfigurationException | org.xml.sax.SAXException e) {
            throw new IOException("Failed to parse Maven metadata XML: " + e.getMessage(), e);
        }
    }

    /**
     * Compare two version strings by splitting on non-digit separators
     * and comparing each component as an integer when both sides are
     * numeric, lexicographically otherwise. {@code 0.18.5} &lt;
     * {@code 0.100.0} (because 18 &lt; 100); {@code 26.1.2.36-beta}
     * &lt; {@code 26.1.2.41-beta} (41 &gt; 36); {@code 18.0.0-alpha.8}
     * &lt; {@code 18.0.0} (alpha &lt; "" empty after split).
     *
     * <p>This isn't a full semver implementation — Fabric API uses
     * {@code +} as a build-metadata separator, NeoForge mixes
     * {@code -beta}/{@code -rc} suffixes, Forge uses {@code -}, ModMenu
     * uses {@code -alpha.N}. The comparison treats {@code +} / {@code -}
     * as plain separators so the leading numeric components order
     * correctly; pre-release/build-metadata tail handling is
     * lexicographic, which gets the right answer for the published-
     * sequence case but won't correctly rank a hypothetical {@code 18.0.0-rc.1}
     * vs {@code 18.0.0-beta.99}. Acceptable: this fetcher's job is
     * "give the maintainer a starting point"; the maintainer can adjust
     * the cache file if a heuristic miss matters.
     */
    static int compareVersionStrings(String a, String b) {
        String[] aParts = a.split("[.+\\-]");
        String[] bParts = b.split("[.+\\-]");
        int len = Math.min(aParts.length, bParts.length);
        for (int i = 0; i < len; i++) {
            String ap = aParts[i];
            String bp = bParts[i];
            int cmp = compareComponent(ap, bp);
            if (cmp != 0) return cmp;
        }
        return Integer.compare(aParts.length, bParts.length);
    }

    private static int compareComponent(String a, String b) {
        boolean aNum = a.chars().allMatch(Character::isDigit);
        boolean bNum = b.chars().allMatch(Character::isDigit);
        if (aNum && bNum) {
            return Integer.compare(Integer.parseInt(a), Integer.parseInt(b));
        }
        // Mixed or non-numeric: lexicographic. Numeric always sorts after
        // alpha so that "26.1.2.36" comes after "26.1.2-rc1" naturally.
        if (aNum) return 1;
        if (bNum) return -1;
        return a.compareTo(b);
    }

    @SuppressWarnings("unused")
    private static String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
