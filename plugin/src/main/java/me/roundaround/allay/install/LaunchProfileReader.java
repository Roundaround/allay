package me.roundaround.allay.install;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads a Mojang-shaped launch profile JSON from a production install
 * directory, recursively merging the {@code inheritsFrom} chain, then
 * returns a {@link LaunchProfile} with rule-resolved JVM/game args and
 * absolute classpath jar paths.
 *
 * <h2>Merge semantics</h2>
 *
 * <ul>
 *   <li><b>Libraries:</b> loader profile's entries override the inherited
 *       profile's entries when their {@code groupId:artifactId[:classifier]}
 *       coord matches. Loader-specific libs that aren't in the parent
 *       just append.</li>
 *   <li><b>JVM / game args:</b> inherited first, then loader. Allows a
 *       loader to add args without rebuilding the entire vanilla launcher
 *       arg list.</li>
 *   <li><b>{@code mainClass}:</b> loader wins (this is the whole point of
 *       a launcher profile in the first place).</li>
 * </ul>
 */
final class LaunchProfileReader {

    private LaunchProfileReader() {}

    static LaunchProfile read(Path installDir, String loaderProfileId) throws IOException {
        ProfileData loader = readProfile(installDir, loaderProfileId);

        ProfileData merged = loader;
        String parentId = loader.inheritsFrom;
        Path vanillaJar = null;
        while (parentId != null) {
            // The vanilla MC jar lives at versions/<id>/<id>.jar for
            // every entry in the chain; capture it before checking for
            // a profile JSON since some installers (Forge) write the
            // jar without a sibling JSON.
            vanillaJar = installDir.resolve("versions").resolve(parentId).resolve(parentId + ".jar");
            Path parentJson = installDir.resolve("versions").resolve(parentId).resolve(parentId + ".json");
            if (!Files.isRegularFile(parentJson)) {
                // Parent profile JSON absent (Forge installer omits the
                // vanilla profile JSON, keeps only the jar). Stop
                // walking. The Mojang libraries we'd otherwise pick up
                // from the parent are provided separately via Allay's
                // resolveGameLibraries output on the runtime classpath.
                // Inject the standard vanilla MC game args though —
                // Minecraft.main requires `--accessToken` / `--version`
                // and the loader's profile doesn't carry them.
                ProfileData synthetic = new ProfileData();
                synthetic.gameArgs.addAll(vanillaGameArgsFallback());
                merged = mergeChildOntoParent(synthetic, merged);
                break;
            }
            ProfileData parent = readProfile(installDir, parentId);
            merged = mergeChildOntoParent(parent, merged);
            parentId = parent.inheritsFrom;
        }
        if (vanillaJar == null) {
            // No inheritsFrom — loader profile IS the root. Its own
            // <id>.jar is the vanilla MC jar.
            vanillaJar = installDir.resolve("versions").resolve(loaderProfileId).resolve(loaderProfileId + ".jar");
        }

        List<Path> classpath = new ArrayList<>();
        Path librariesDir = installDir.resolve("libraries");
        for (LibraryEntry lib : merged.libraries.values()) {
            classpath.add(librariesDir.resolve(lib.path));
        }
        // Vanilla MC jar always last so FML's libraryDirectory swap can
        // win on patched-MC class loading where applicable (NeoForge
        // loads patched MC from libraries/net/neoforged/minecraft-client-patched/…
        // at runtime; vanilla MC jar serves as a fallback).
        classpath.add(vanillaJar);

        return new LaunchProfile(
                merged.mainClass,
                List.copyOf(merged.jvmArgs),
                List.copyOf(merged.gameArgs),
                List.copyOf(classpath),
                vanillaJar);
    }

    private static ProfileData readProfile(Path installDir, String id) throws IOException {
        Path profileFile = installDir.resolve("versions").resolve(id).resolve(id + ".json");
        if (!Files.isRegularFile(profileFile)) {
            throw new IOException("Launch profile not found: " + profileFile
                    + " (install may be incomplete or profile id is wrong).");
        }
        JsonObject root = JsonParser.parseString(Files.readString(profileFile)).getAsJsonObject();

        ProfileData data = new ProfileData();
        data.mainClass = root.has("mainClass") ? root.get("mainClass").getAsString() : null;
        data.inheritsFrom = root.has("inheritsFrom") ? root.get("inheritsFrom").getAsString() : null;

        if (root.has("libraries")) {
            for (JsonElement el : root.getAsJsonArray("libraries")) {
                JsonObject lib = el.getAsJsonObject();
                JsonArray rules = lib.has("rules") ? lib.getAsJsonArray("rules") : null;
                if (!RuleResolver.rulesAllow(rules)) {
                    continue;
                }
                String name = lib.get("name").getAsString();
                String path = libraryPath(lib, name);
                String key = libraryKey(name);
                data.libraries.put(key, new LibraryEntry(name, path));
            }
        }

        if (root.has("arguments")) {
            JsonObject args = root.getAsJsonObject("arguments");
            if (args.has("jvm")) {
                addArgs(args.getAsJsonArray("jvm"), data.jvmArgs);
            }
            if (args.has("game")) {
                addArgs(args.getAsJsonArray("game"), data.gameArgs);
            }
        }
        return data;
    }

    /**
     * Either {@code library.downloads.artifact.path} when present (Mojang
     * + NeoForge profile shape) or derived from the maven coord (older
     * launcher format that omits explicit paths).
     */
    private static String libraryPath(JsonObject lib, String name) {
        if (lib.has("downloads")) {
            JsonObject downloads = lib.getAsJsonObject("downloads");
            if (downloads.has("artifact")) {
                JsonObject artifact = downloads.getAsJsonObject("artifact");
                if (artifact.has("path")) {
                    return artifact.get("path").getAsString();
                }
            }
        }
        return mavenCoordToPath(name);
    }

    /**
     * {@code group:artifact:version[:classifier]} → relative path under
     * a Maven local layout. Used as the {@code downloads.artifact.path}
     * fallback for profiles that omit it.
     */
    private static String mavenCoordToPath(String coord) {
        String[] parts = coord.split(":");
        String group = parts[0].replace('.', '/');
        String artifact = parts[1];
        String version = parts[2];
        String classifier = parts.length > 3 ? "-" + parts[3] : "";
        return group + "/" + artifact + "/" + version + "/"
                + artifact + "-" + version + classifier + ".jar";
    }

    /**
     * Override key for the loader-wins library merge — group:artifact[:classifier],
     * stripping version so a newer loader-pinned version overrides an
     * older inherited one.
     */
    private static String libraryKey(String coord) {
        String[] parts = coord.split(":");
        StringBuilder sb = new StringBuilder(parts[0]).append(':').append(parts[1]);
        if (parts.length > 3) {
            sb.append(':').append(parts[3]);
        }
        return sb.toString();
    }

    private static void addArgs(JsonArray arr, List<String> out) {
        for (JsonElement el : arr) {
            if (el.isJsonPrimitive()) {
                out.add(el.getAsString());
            } else if (el.isJsonObject()) {
                JsonObject obj = el.getAsJsonObject();
                JsonArray rules = obj.has("rules") ? obj.getAsJsonArray("rules") : null;
                if (!RuleResolver.rulesAllow(rules)) {
                    continue;
                }
                JsonElement value = obj.get("value");
                if (value.isJsonPrimitive()) {
                    out.add(value.getAsString());
                } else if (value.isJsonArray()) {
                    for (JsonElement v : value.getAsJsonArray()) {
                        out.add(v.getAsString());
                    }
                }
            }
        }
    }

    private static ProfileData mergeChildOntoParent(ProfileData parent, ProfileData child) {
        ProfileData merged = new ProfileData();
        merged.mainClass = child.mainClass != null ? child.mainClass : parent.mainClass;
        merged.inheritsFrom = parent.inheritsFrom;
        // Library merge: parent first, child overrides by key.
        merged.libraries.putAll(parent.libraries);
        merged.libraries.putAll(child.libraries);
        // Args: parent first, then child appends.
        merged.jvmArgs.addAll(parent.jvmArgs);
        merged.jvmArgs.addAll(child.jvmArgs);
        merged.gameArgs.addAll(parent.gameArgs);
        merged.gameArgs.addAll(child.gameArgs);
        return merged;
    }

    /**
     * Canonical vanilla MC game args (the set Mojang's launcher passes
     * to {@code net.minecraft.client.main.Main}). Used as a fallback
     * when the vanilla profile JSON isn't present in the install dir
     * (Forge's installer is one such case — it ships the vanilla jar
     * but not the JSON). {@code LaunchProfileArgs} substitutes the
     * {@code ${variable}} placeholders at task-execution time.
     */
    private static List<String> vanillaGameArgsFallback() {
        return List.of(
                "--username", "${auth_player_name}",
                "--version", "${version_name}",
                "--gameDir", "${game_directory}",
                "--assetsDir", "${assets_root}",
                "--assetIndex", "${assets_index_name}",
                "--uuid", "${auth_uuid}",
                "--accessToken", "${auth_access_token}",
                "--clientId", "${clientid}",
                "--xuid", "${auth_xuid}",
                "--userType", "${user_type}",
                "--versionType", "${version_type}");
    }

    private static final class ProfileData {
        String mainClass;
        String inheritsFrom;
        final Map<String, LibraryEntry> libraries = new LinkedHashMap<>();
        final List<String> jvmArgs = new ArrayList<>();
        final List<String> gameArgs = new ArrayList<>();
    }

    private record LibraryEntry(String name, String path) {}
}
