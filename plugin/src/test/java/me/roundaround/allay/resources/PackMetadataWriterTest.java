package me.roundaround.allay.resources;

import com.google.gson.JsonObject;
import me.roundaround.allay.game.PackVersion;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackMetadataWriterTest {

    /** Real numbers from the MC 26.2 client jar's version.json. */
    private static final PackVersion MC_26_2 = new PackVersion(88, 0, 107, 1);

    /** Real numbers from the MC 26.1 client jar's version.json. */
    private static final PackVersion MC_26_1 = new PackVersion(84, 0, 101, 1);

    @TempDir
    Path tempDir;

    @Test
    void writesPackMcmetaWhenConsumerHasNone() throws IOException {
        Path primary = tempDir.resolve("primary");
        Path output = tempDir.resolve("out");
        Files.createDirectories(primary);

        PackMetadataWriter.writeIfMissing(primary, List.of(), "My cool mod", "testmod", MC_26_2, output);

        Path emitted = output.resolve("pack.mcmeta");
        assertTrue(Files.isRegularFile(emitted), "pack.mcmeta should be emitted");
        JsonObject root = parse(emitted);
        JsonObject pack = root.getAsJsonObject("pack");
        assertNotNull(pack, "root should have a pack section");
        assertEquals("My cool mod", pack.get("description").getAsString());
        assertTrue(pack.has("pack_format"), "pack_format must be present for Forge's strict parser");
        assertTrue(pack.get("pack_format").getAsInt() > 0);
    }

    @Test
    void skipsWhenConsumerAuthoredInPrimary() throws IOException {
        Path primary = tempDir.resolve("primary");
        Files.createDirectories(primary);
        Files.writeString(primary.resolve("pack.mcmeta"), "{\"pack\":{\"description\":\"hand-rolled\",\"pack_format\":1}}");
        Path output = tempDir.resolve("out");

        PackMetadataWriter.writeIfMissing(primary, List.of(), "DSL desc", "testmod", MC_26_2, output);

        assertFalse(Files.exists(output.resolve("pack.mcmeta")),
                "Allay should not overwrite an authored pack.mcmeta");
    }

    @Test
    void skipsWhenConsumerAuthoredInAdditionalDir() throws IOException {
        // Source-merged multi-loader layout: primary is the loader subproject's
        // resources dir, additional is the common one — and the consumer may
        // have put pack.mcmeta in either.
        Path primary = tempDir.resolve("loader-resources");
        Path common = tempDir.resolve("common-resources");
        Files.createDirectories(primary);
        Files.createDirectories(common);
        Files.writeString(common.resolve("pack.mcmeta"), "{\"pack\":{\"description\":\"common\",\"pack_format\":1}}");
        Path output = tempDir.resolve("out");

        PackMetadataWriter.writeIfMissing(primary, List.of(common), "DSL", "testmod", MC_26_2, output);

        assertFalse(Files.exists(output.resolve("pack.mcmeta")),
                "Authored pack.mcmeta in any srcDir should suppress generation");
    }

    @Test
    void fallsBackToModIdWhenDescriptionIsNull() throws IOException {
        Path output = tempDir.resolve("out");

        PackMetadataWriter.writeIfMissing(null, List.of(), null, "testmod", MC_26_2, output);

        JsonObject pack = parse(output.resolve("pack.mcmeta")).getAsJsonObject("pack");
        assertEquals("testmod", pack.get("description").getAsString());
    }

    @Test
    void fallsBackToModIdWhenDescriptionIsBlank() throws IOException {
        Path output = tempDir.resolve("out");

        PackMetadataWriter.writeIfMissing(null, List.of(), "   ", "testmod", MC_26_2, output);

        JsonObject pack = parse(output.resolve("pack.mcmeta")).getAsJsonObject("pack");
        assertEquals("testmod", pack.get("description").getAsString());
    }

    @Test
    void writesWhenPrimaryResourcesDirIsNull() throws IOException {
        // Edge case: source set with no resource roots at all. Should still
        // emit since there's no authored file to defer to.
        Path output = tempDir.resolve("out");

        PackMetadataWriter.writeIfMissing(null, List.of(), "desc", "testmod", MC_26_2, output);

        assertTrue(Files.isRegularFile(output.resolve("pack.mcmeta")));
    }

    @Test
    void emittedFileIsValidJsonWithExpectedShape() throws IOException {
        Path output = tempDir.resolve("out");

        PackMetadataWriter.writeIfMissing(null, List.of(), "desc", "testmod", MC_26_2, output);

        // Confirm it parses and matches the {"pack": {description, pack_format,
        // min_format, max_format}} shape that Pack.readPackMetadata accepts on
        // every supported loader. MC 26.1's strict parser requires min_format
        // and max_format on any pack with pack_format > 64.
        JsonObject root = parse(output.resolve("pack.mcmeta"));
        assertEquals(1, root.size(), "Top-level should contain only the pack section");
        JsonObject pack = root.getAsJsonObject("pack");
        assertEquals(4, pack.size(),
                "Pack section should contain description + pack_format + min_format + max_format");
        assertTrue(pack.has("min_format"), "min_format required when pack_format > 64");
        assertTrue(pack.has("max_format"), "max_format required when pack_format > 64");
        assertEquals(2, pack.getAsJsonArray("min_format").size(),
                "min_format is a [major, minor] pair");
        assertEquals(2, pack.getAsJsonArray("max_format").size(),
                "max_format is a [major, minor] pair");
    }

    @Test
    void packFormatTracksTheTargetedMinecraftVersion() throws IOException {
        // The regression this whole input exists for. One plugin build serves
        // every supported MC version, so the emitted pack_format has to follow
        // the version being built rather than a constant compiled into Allay.
        // 26.1 declares resource_major 84; 26.2 declares 88.
        Path out261 = tempDir.resolve("out-26-1");
        Path out262 = tempDir.resolve("out-26-2");

        PackMetadataWriter.writeIfMissing(null, List.of(), "desc", "testmod", MC_26_1, out261);
        PackMetadataWriter.writeIfMissing(null, List.of(), "desc", "testmod", MC_26_2, out262);

        assertEquals(84, packFormatOf(out261));
        assertEquals(88, packFormatOf(out262));
    }

    @Test
    void compatRangeCarriesTheMinorComponent() throws IOException {
        // min_format / max_format are [major, minor] pairs; a non-zero minor
        // from the game's version.json must survive into both, not be
        // flattened to zero.
        Path output = tempDir.resolve("out");

        PackMetadataWriter.writeIfMissing(
                null, List.of(), "desc", "testmod", new PackVersion(88, 3, 107, 1), output);

        JsonObject pack = parse(output.resolve("pack.mcmeta")).getAsJsonObject("pack");
        assertEquals(88, pack.getAsJsonArray("min_format").get(0).getAsInt());
        assertEquals(3, pack.getAsJsonArray("min_format").get(1).getAsInt());
        assertEquals(88, pack.getAsJsonArray("max_format").get(0).getAsInt());
        assertEquals(3, pack.getAsJsonArray("max_format").get(1).getAsInt());
    }

    private static int packFormatOf(Path outputDir) throws IOException {
        return parse(outputDir.resolve("pack.mcmeta"))
                .getAsJsonObject("pack").get("pack_format").getAsInt();
    }

    private static JsonObject parse(Path file) throws IOException {
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }
}
