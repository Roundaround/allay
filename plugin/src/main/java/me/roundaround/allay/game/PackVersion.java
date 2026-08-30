package me.roundaround.allay.game;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.gradle.api.GradleException;

/**
 * The resource- and data-pack format numbers Minecraft declares for
 * itself, read out of the {@code version.json} the client JAR carries at
 * its root.
 *
 * <p>Not to be confused with the Mojang <em>launcher</em> metadata, which
 * lives at {@code {gameCache}/versions/{id}/version.json} and shares the
 * filename but not the schema — that one carries downloads, libraries and
 * {@code javaVersion}, and has no pack format in it at all. The pack
 * numbers are only inside the JAR.
 *
 * <p>These change with almost every Minecraft release (26.1 → 84/101,
 * 26.2 → 88/107), which is exactly why they can't be a constant: Allay
 * serves every supported MC version from one plugin build, so a value
 * that varies per version has to be read per version.
 *
 * @param resourceMajor {@code pack_version.resource_major}
 * @param resourceMinor {@code pack_version.resource_minor}
 * @param dataMajor     {@code pack_version.data_major}
 * @param dataMinor     {@code pack_version.data_minor}
 */
public record PackVersion(
        int resourceMajor,
        int resourceMinor,
        int dataMajor,
        int dataMinor) {

    /** Path of the descriptor inside the client JAR. */
    public static final String VERSION_JSON_ENTRY = "version.json";

    /**
     * Parse the client JAR's {@code version.json} content.
     *
     * @throws GradleException when the document is unparseable or has no
     *                         {@code pack_version} object — both mean the
     *                         JAR isn't what we think it is, and guessing
     *                         a pack format is worse than failing.
     */
    public static PackVersion fromVersionJson(String json, String describeSource) {
        JsonObject root;
        try {
            root = JsonParser.parseString(json).getAsJsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            throw new GradleException(
                    "Allay: could not parse " + VERSION_JSON_ENTRY + " from " + describeSource
                            + ". The client JAR may be corrupt — run `./gradlew cleanGameArtifacts`"
                            + " and build again.", e);
        }
        JsonObject packVersion = root.getAsJsonObject("pack_version");
        if (packVersion == null) {
            throw new GradleException(
                    "Allay: " + VERSION_JSON_ENTRY + " in " + describeSource
                            + " has no `pack_version` object, so the resource pack format"
                            + " can't be determined. Hand-author a pack.mcmeta in your"
                            + " resources to bypass Allay's writer.");
        }
        // resource_minor / data_minor are absent on older descriptors; 0 is
        // the value MC itself assumes there, and the majors are what the
        // strict parser actually gates on.
        return new PackVersion(
                require(packVersion, "resource_major", describeSource),
                optional(packVersion, "resource_minor"),
                require(packVersion, "data_major", describeSource),
                optional(packVersion, "data_minor"));
    }

    /** Round-trips through the sidecar {@code pack-version.json}. */
    public String toJson() {
        return new Gson().toJson(this);
    }

    public static PackVersion fromJson(String json) {
        return new Gson().fromJson(json, PackVersion.class);
    }

    private static int require(JsonObject packVersion, String field, String describeSource) {
        if (!packVersion.has(field)) {
            throw new GradleException(
                    "Allay: pack_version in " + describeSource + " has no `" + field + "` field.");
        }
        return packVersion.get(field).getAsInt();
    }

    private static int optional(JsonObject packVersion, String field) {
        return packVersion.has(field) ? packVersion.get(field).getAsInt() : 0;
    }
}
