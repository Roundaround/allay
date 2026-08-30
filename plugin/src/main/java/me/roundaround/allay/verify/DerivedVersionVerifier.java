package me.roundaround.allay.verify;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.roundaround.allay.game.PackVersion;
import me.roundaround.allay.util.toml.TomlDocument;
import me.roundaround.allay.util.toml.TomlTable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Compares what a build emitted against what the targeted Minecraft
 * version's own metadata says it should have emitted.
 *
 * <p>Allay builds every supported Minecraft version from one plugin
 * build, so a value that should vary per version but doesn't goes quiet
 * rather than failing at a fork point — nothing announces it until
 * someone checks out an older branch. These checks are the announcement.
 *
 * <p>Only Allay's own output is inspected ({@code build/allay/resources/}).
 * Where a consumer hand-authored the file instead, there is no derivation
 * to verify and the check reports {@link DerivedVersionCheck.Status#SKIP}
 * with the reason.
 */
public final class DerivedVersionVerifier {

    public static final String LOADER_CHAIN = "loader-chain";
    public static final String PACK_FORMAT = "pack-format";
    public static final String PACK_COMPAT_RANGE = "pack-compat-range";
    public static final String MINECRAFT_DEPENDENCY = "minecraft-dependency";

    private static final String PACK_MCMETA = "pack.mcmeta";

    private DerivedVersionVerifier() {
    }

    /**
     * @param emittedResourcesDir {@code populateModResources}' output root.
     *                            May not exist when the task was disabled.
     * @param packVersion         The pack numbers read out of the client
     *                            JAR's own {@code version.json}.
     * @param presentTaskNames    Allay task names registered on the project.
     * @param requiredTaskNames   The subset whose absence means the loader
     *                            chain never got configured.
     */
    public record Inputs(
            Path emittedResourcesDir,
            PackVersion packVersion,
            String minecraftVersion,
            String loaderId,
            String modId,
            String modManifestPath,
            Set<String> presentTaskNames,
            Set<String> requiredTaskNames) {
    }

    public static List<DerivedVersionCheck> verify(Inputs inputs) throws IOException {
        List<DerivedVersionCheck> checks = new ArrayList<>();
        checks.add(checkLoaderChain(inputs));
        JsonObject pack = readEmittedPack(inputs);
        checks.add(checkPackFormat(pack, inputs.packVersion()));
        checks.add(checkPackCompatRange(pack, inputs.packVersion()));
        checks.add(checkMinecraftDependency(inputs));
        return checks;
    }

    /**
     * The one check that isn't about a derived value: it catches a build
     * that reported success having configured no loader chain at all.
     * AL-075 degrades a project with unresolvable {@code =latest}
     * sentinels to java-library-only rather than throwing, which is right
     * for a developer about to run {@code allayResolveVersions} and wrong
     * for a CI matrix cell that would otherwise go green having built
     * nothing loader-shaped.
     */
    private static DerivedVersionCheck checkLoaderChain(Inputs inputs) {
        Set<String> missing = new LinkedHashSet<>(inputs.requiredTaskNames());
        missing.removeAll(inputs.presentTaskNames());
        String required = String.join(", ", inputs.requiredTaskNames());
        if (missing.isEmpty()) {
            return DerivedVersionCheck.pass(LOADER_CHAIN, required, required);
        }
        return DerivedVersionCheck.fail(
                LOADER_CHAIN,
                String.join(", ", inputs.presentTaskNames()),
                required,
                "Allay configured no loader chain for this project — missing "
                        + String.join(", ", missing) + ". The build can still report success"
                        + " while producing nothing loader-shaped; run"
                        + " `./gradlew allayResolveVersions` if the version cache is empty"
                        + " for this Minecraft version.");
    }

    private static JsonObject readEmittedPack(Inputs inputs) throws IOException {
        Path dir = inputs.emittedResourcesDir();
        if (dir == null) {
            return null;
        }
        Path file = dir.resolve(PACK_MCMETA);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        JsonObject root = JsonParser.parseString(
                Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        return root.getAsJsonObject("pack");
    }

    private static DerivedVersionCheck checkPackFormat(JsonObject pack, PackVersion packVersion) {
        if (pack == null) {
            return DerivedVersionCheck.skip(PACK_FORMAT, skippedPackReason());
        }
        int expected = packVersion.resourceMajor();
        JsonElement emitted = pack.get("pack_format");
        if (emitted == null) {
            return DerivedVersionCheck.fail(PACK_FORMAT, "(absent)", String.valueOf(expected),
                    "pack.mcmeta has no `pack_format`.");
        }
        if (emitted.getAsInt() != expected) {
            return DerivedVersionCheck.fail(PACK_FORMAT, emitted.getAsString(), String.valueOf(expected),
                    "pack.mcmeta declares a resource pack format the targeted Minecraft version"
                            + " does not use. The game reads this pack as the wrong format revision.");
        }
        return DerivedVersionCheck.pass(PACK_FORMAT, emitted.getAsString(), String.valueOf(expected));
    }

    /**
     * Minecraft's strict parser requires {@code min_format} and
     * {@code max_format} on any pack declaring {@code pack_format > 64},
     * and reads each as a {@code [major, minor]} pair.
     */
    private static DerivedVersionCheck checkPackCompatRange(JsonObject pack, PackVersion packVersion) {
        if (pack == null) {
            return DerivedVersionCheck.skip(PACK_COMPAT_RANGE, skippedPackReason());
        }
        String expected = "[" + packVersion.resourceMajor() + ", " + packVersion.resourceMinor() + "]";
        List<String> problems = new ArrayList<>();
        List<String> emitted = new ArrayList<>();
        for (String field : List.of("min_format", "max_format")) {
            JsonElement value = pack.get(field);
            String rendered = value == null ? "(absent)" : value.toString();
            emitted.add(field + "=" + rendered);
            if (value == null) {
                if (packVersion.resourceMajor() > 64) {
                    problems.add(field + " is absent, and Minecraft requires it for pack_format "
                            + packVersion.resourceMajor());
                }
                continue;
            }
            if (!value.isJsonArray() || value.getAsJsonArray().size() != 2) {
                problems.add(field + " is not a [major, minor] pair");
                continue;
            }
            int major = value.getAsJsonArray().get(0).getAsInt();
            int minor = value.getAsJsonArray().get(1).getAsInt();
            if (major != packVersion.resourceMajor() || minor != packVersion.resourceMinor()) {
                problems.add(field + " declares [" + major + ", " + minor + "]");
            }
        }
        String emittedText = String.join(" ", emitted);
        if (problems.isEmpty()) {
            return DerivedVersionCheck.pass(PACK_COMPAT_RANGE, emittedText, expected);
        }
        return DerivedVersionCheck.fail(PACK_COMPAT_RANGE, emittedText, expected,
                String.join("; ", problems) + ".");
    }

    private static String skippedPackReason() {
        return "Allay emitted no " + PACK_MCMETA + " — the consumer authored one, which"
                + " suppresses Allay's writer, so there is no derived value to check.";
    }

    /**
     * The mod must claim the Minecraft version it was built against and
     * must not claim the next Minecraft line. Stated as two membership
     * questions rather than as an expected literal, so the check stays
     * independent of the code that emitted the range and stays true for
     * a consumer who hand-wrote a wider-but-still-bounded one.
     */
    private static DerivedVersionCheck checkMinecraftDependency(Inputs inputs) throws IOException {
        Path dir = inputs.emittedResourcesDir();
        Path manifest = dir == null ? null : dir.resolve(inputs.modManifestPath());
        if (manifest == null || !Files.isRegularFile(manifest)) {
            return DerivedVersionCheck.skip(MINECRAFT_DEPENDENCY,
                    "Allay emitted no " + inputs.modManifestPath() + ", so there is no derived"
                            + " dependency range to check.");
        }
        String declared = readDeclaredMinecraftDependency(manifest, inputs);
        if (declared == null) {
            return DerivedVersionCheck.skip(MINECRAFT_DEPENDENCY,
                    "No Minecraft dependency in the emitted " + inputs.modManifestPath() + ".");
        }

        String mc = inputs.minecraftVersion();
        String next = VersionRanges.nextMinorLine(mc);
        String expected = next == null
                ? "admits " + mc
                : "admits " + mc + ", excludes " + next;
        boolean admitsSelf;
        boolean admitsNext;
        try {
            admitsSelf = admits(inputs.loaderId(), declared, mc);
            admitsNext = next != null && admits(inputs.loaderId(), declared, next);
        } catch (VersionRanges.UnsupportedSyntaxException e) {
            return DerivedVersionCheck.skip(MINECRAFT_DEPENDENCY,
                    "Declared range \"" + declared + "\" uses syntax the verifier does not"
                            + " model (" + e.getMessage() + "), so it was not evaluated.");
        }

        if (!admitsSelf) {
            return DerivedVersionCheck.fail(MINECRAFT_DEPENDENCY, declared, expected,
                    "The mod does not declare compatibility with the Minecraft version it"
                            + " was built against.");
        }
        if (next == null) {
            return DerivedVersionCheck.skip(MINECRAFT_DEPENDENCY,
                    "Minecraft version \"" + mc + "\" has no numeric minor, so there is no next"
                            + " line to bound against; the declared range \"" + declared
                            + "\" admits it and was not checked for an upper bound.");
        }
        if (admitsNext) {
            return DerivedVersionCheck.fail(MINECRAFT_DEPENDENCY, declared, expected,
                    "The range is unbounded upward: it also admits Minecraft " + next
                            + ", so the loader will accept this build against a Minecraft"
                            + " release it was never compiled for.");
        }
        return DerivedVersionCheck.pass(MINECRAFT_DEPENDENCY, declared, expected);
    }

    private static boolean admits(String loaderId, String declared, String version) {
        if ("fabric".equals(loaderId)) {
            return VersionRanges.fabricAdmits(declared, version);
        }
        return VersionRanges.mavenRangeAdmits(declared, version);
    }

    private static String readDeclaredMinecraftDependency(Path manifest, Inputs inputs)
            throws IOException {
        String content = Files.readString(manifest, StandardCharsets.UTF_8);
        if ("fabric".equals(inputs.loaderId())) {
            JsonObject depends = JsonParser.parseString(content).getAsJsonObject()
                    .getAsJsonObject("depends");
            if (depends == null) {
                return null;
            }
            JsonElement minecraft = depends.get("minecraft");
            return minecraft == null ? null : minecraft.getAsString();
        }
        List<TomlTable> deps = TomlDocument.parse(content)
                .getOrElse(List.of("dependencies", inputs.modId()), List.<TomlTable>of());
        for (TomlTable dep : deps) {
            if ("minecraft".equals(dep.get("modId")) && dep.get("versionRange") instanceof String range) {
                return range;
            }
        }
        return null;
    }
}
