package me.roundaround.allay.resources;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.roundaround.allay.game.PackVersion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Synthesizes a minimal {@code pack.mcmeta} at the populate output's
 * root so the consumer's mod jar carries a valid resource pack header.
 * Loader-agnostic — every loader's resource-pack registration consults
 * the same vanilla file, but only some tolerate its absence:
 *
 * <ul>
 *   <li><b>Fabric</b>: synthesizes a default when missing — no warning,
 *       resources still loaded.</li>
 *   <li><b>NeoForge</b>: {@code ResourcePackLoader.readWithOptionalMeta}
 *       returns a default {@code Pack.Metadata} when the JSON section is
 *       absent — resources still loaded.</li>
 *   <li><b>Forge</b>: {@code ResourcePackLoader.findPacks} calls vanilla
 *       {@code Pack.readPackMetadata}, which returns {@code null} on
 *       missing metadata. The per-mod pack is dropped silently (only a
 *       {@code "Missing metadata in pack mod:{modId}"} warning logged),
 *       and every blockstate / model / texture from the mod renders as
 *       the magenta/black missing texture in dev runs.</li>
 * </ul>
 *
 * <p>The skip-if-authored rule lets a consumer override Allay's defaults
 * (e.g. to set a translation-keyed description or a custom pack format).
 * Every resource srcDir is checked, not just the primary, so a
 * {@code pack.mcmeta} hand-authored in {@code common/src/main/resources/}
 * still wins in a source-merged multi-loader layout.
 */
public final class PackMetadataWriter {

    private static final String FILENAME = "pack.mcmeta";

    private PackMetadataWriter() {
    }

    /**
     * Emit {@code pack.mcmeta} into {@code outputDir} unless the consumer
     * already authored one in any of their resource roots.
     *
     * @param primaryResourcesDir First resource srcDir (typically the
     *                            loader subproject's
     *                            {@code src/main/resources/}). May be
     *                            {@code null} when the source set has no
     *                            resource roots at all.
     * @param additionalResourcesDirs Additional resource srcDirs (e.g.
     *                                the source-merged {@code common/src/main/resources/}).
     *                                May be empty; entries are skipped
     *                                when not directories.
     * @param description Mod description, surfaced as the pack
     *                    description field. Falls back to
     *                    {@code fallbackName} when null or blank.
     * @param fallbackName Last-ditch description when neither
     *                     {@code description} nor an authored pack.mcmeta
     *                     is available — typically the modId.
     * @param packVersion The targeted Minecraft version's own pack format
     *                    numbers, read from its client JAR. Never a
     *                    hardcoded default — the values differ per MC
     *                    release and Allay builds every supported one.
     * @param outputDir Populate task output root; the file lands at
     *                  {@code outputDir/pack.mcmeta}.
     */
    public static void writeIfMissing(
            Path primaryResourcesDir,
            List<Path> additionalResourcesDirs,
            String description,
            String fallbackName,
            PackVersion packVersion,
            Path outputDir) throws IOException {
        if (consumerAuthored(primaryResourcesDir, additionalResourcesDirs)) {
            return;
        }
        Files.createDirectories(outputDir);
        Path target = outputDir.resolve(FILENAME);
        Files.writeString(target, buildContent(description, fallbackName, packVersion));
    }

    private static boolean consumerAuthored(Path primary, List<Path> additional) {
        if (primary != null && Files.isRegularFile(primary.resolve(FILENAME))) {
            return true;
        }
        for (Path dir : additional) {
            if (dir != null && Files.isRegularFile(dir.resolve(FILENAME))) {
                return true;
            }
        }
        return false;
    }

    private static String buildContent(String description, String fallbackName, PackVersion packVersion) {
        String resolved = description == null || description.isBlank() ? fallbackName : description;
        JsonObject pack = new JsonObject();
        pack.addProperty("description", resolved);
        pack.addProperty("pack_format", packVersion.resourceMajor());
        // MC's strict parser requires min_format + max_format on any pack
        // declaring pack_format > 64 (the cutoff at which the
        // [major, minor] compat-range fields became mandatory). Without
        // them MC logs "Pack declares support for version newer than 64,
        // but is missing mandatory fields min_format and max_format" and
        // falls back to a default pack type. Both pin to the exact version
        // built against; widening the range is a consumer concern, and a
        // consumer that needs it can hand-author pack.mcmeta to suppress
        // this writer entirely.
        pack.add("min_format", formatRange(packVersion.resourceMajor(), packVersion.resourceMinor()));
        pack.add("max_format", formatRange(packVersion.resourceMajor(), packVersion.resourceMinor()));
        JsonObject root = new JsonObject();
        root.add("pack", pack);
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
    }

    private static JsonArray formatRange(int major, int minor) {
        JsonArray range = new JsonArray(2);
        range.add(major);
        range.add(minor);
        return range;
    }
}
