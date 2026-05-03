package me.roundaround.allay.resources;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.roundaround.allay.annotations.ScanResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MixinConfigGeneratorTest {

    @TempDir
    Path tempDir;

    @Test
    void filenameDerivesFromModIdAndPackageWithUnderscores() {
        assertEquals("mymod.com_example_mymod_mixin.mixins.json",
                MixinConfigGenerator.filenameFor("mymod", "com.example.mymod.mixin"));
        assertEquals("trove.me_roundaround_trove_mixin_client.mixins.json",
                MixinConfigGenerator.filenameFor("trove", "me.roundaround.trove.mixin.client"));
    }

    @Test
    void packageHasMixinSegmentMatchesAnyDottedSegment() {
        assertTrue(MixinConfigGenerator.packageHasMixinSegment("com.example.mymod.mixin"));
        assertTrue(MixinConfigGenerator.packageHasMixinSegment("com.example.mymod.mixin.client"));
        assertTrue(MixinConfigGenerator.packageHasMixinSegment("com.mixin.example"));
        assertFalse(MixinConfigGenerator.packageHasMixinSegment("com.example.mymod"));
        // Substring "mixin" without being its own segment doesn't count.
        assertFalse(MixinConfigGenerator.packageHasMixinSegment("com.example.mymodmixin"));
    }

    @Test
    void generatesStubAndPopulatesMixinsBucketForCommonMixin() throws IOException {
        Map<String, ScanResult.MixinInfo> mixins = new LinkedHashMap<>();
        mixins.put("com.example.mymod.mixin.PlayerMixin",
                new ScanResult.MixinInfo("mixins", List.of("net.minecraft.world.entity.player.Player")));

        Path out = tempDir.resolve("out");
        List<String> written = MixinConfigGenerator.generate("mymod", mixins, null, out);

        assertEquals(List.of("mymod.com_example_mymod_mixin.mixins.json"), written);
        JsonObject config = readJson(out.resolve("mymod.com_example_mymod_mixin.mixins.json"));
        assertEquals(true, config.get("required").getAsBoolean());
        assertEquals("0.8", config.get("minVersion").getAsString());
        assertEquals("com.example.mymod.mixin", config.get("package").getAsString());
        assertEquals(1, config.getAsJsonObject("injectors").get("defaultRequire").getAsInt());
        assertEquals("PlayerMixin", config.getAsJsonArray("mixins").get(0).getAsString());
    }

    @Test
    void bucketsByEnvAndSortsAlphabetically() throws IOException {
        Map<String, ScanResult.MixinInfo> mixins = new LinkedHashMap<>();
        mixins.put("com.example.mymod.mixin.ZebraMixin",
                new ScanResult.MixinInfo("mixins", List.of("net.minecraft.A")));
        mixins.put("com.example.mymod.mixin.AppleMixin",
                new ScanResult.MixinInfo("mixins", List.of("net.minecraft.B")));
        mixins.put("com.example.mymod.mixin.MinecraftClientMixin",
                new ScanResult.MixinInfo("client", List.of("net.minecraft.client.Minecraft")));
        mixins.put("com.example.mymod.mixin.MinecraftServerMixin",
                new ScanResult.MixinInfo("server", List.of("net.minecraft.server.MinecraftServer")));

        Path out = tempDir.resolve("out");
        MixinConfigGenerator.generate("mymod", mixins, null, out);

        JsonObject config = readJson(out.resolve("mymod.com_example_mymod_mixin.mixins.json"));
        // mixins bucket — alphabetical: AppleMixin then ZebraMixin
        assertEquals("AppleMixin", config.getAsJsonArray("mixins").get(0).getAsString());
        assertEquals("ZebraMixin", config.getAsJsonArray("mixins").get(1).getAsString());
        // each env present with one entry
        assertEquals(1, config.getAsJsonArray("client").size());
        assertEquals("MinecraftClientMixin", config.getAsJsonArray("client").get(0).getAsString());
        assertEquals(1, config.getAsJsonArray("server").size());
        assertEquals("MinecraftServerMixin", config.getAsJsonArray("server").get(0).getAsString());
    }

    @Test
    void outputKeyOrderIsCanonical() throws IOException {
        Map<String, ScanResult.MixinInfo> mixins = new LinkedHashMap<>();
        // Add server BEFORE client + mixins to prove ordering doesn't follow input order.
        mixins.put("com.example.mymod.mixin.A",
                new ScanResult.MixinInfo("server", List.of("X")));
        mixins.put("com.example.mymod.mixin.B",
                new ScanResult.MixinInfo("client", List.of("Y")));
        mixins.put("com.example.mymod.mixin.C",
                new ScanResult.MixinInfo("mixins", List.of("Z")));

        Path out = tempDir.resolve("out");
        MixinConfigGenerator.generate("mymod", mixins, null, out);

        String rendered = Files.readString(out.resolve("mymod.com_example_mymod_mixin.mixins.json"));
        int mixinsAt = rendered.indexOf("\"mixins\"");
        int clientAt = rendered.indexOf("\"client\"");
        int serverAt = rendered.indexOf("\"server\"");
        // SPEC §5.5: mixins → client → server → other (alpha)
        assertTrue(mixinsAt > 0 && mixinsAt < clientAt && clientAt < serverAt,
                "Env keys should appear in canonical order, got: " + rendered);
    }

    @Test
    void preservesUserSetTopLevelKeysFromExistingConfig() throws IOException {
        Path resources = tempDir.resolve("resources");
        Files.createDirectories(resources);
        Files.writeString(resources.resolve("mymod.com_example_mymod_mixin.mixins.json"), """
                {
                  "required": true,
                  "minVersion": "0.8",
                  "package": "com.example.mymod.mixin",
                  "compatibilityLevel": "JAVA_21",
                  "injectors": {"defaultRequire": 1}
                }
                """);

        Map<String, ScanResult.MixinInfo> mixins = new LinkedHashMap<>();
        mixins.put("com.example.mymod.mixin.PlayerMixin",
                new ScanResult.MixinInfo("mixins", List.of("net.minecraft.A")));

        Path out = tempDir.resolve("out");
        MixinConfigGenerator.generate("mymod", mixins, resources, out);

        JsonObject config = readJson(out.resolve("mymod.com_example_mymod_mixin.mixins.json"));
        assertEquals("JAVA_21", config.get("compatibilityLevel").getAsString(),
                "user-set compatibilityLevel preserved from existing config");
        assertEquals("PlayerMixin", config.getAsJsonArray("mixins").get(0).getAsString());
    }

    @Test
    void mergesUserSetEnvEntriesWithDiscovered() throws IOException {
        Path resources = tempDir.resolve("resources");
        Files.createDirectories(resources);
        Files.writeString(resources.resolve("mymod.com_example_mymod_mixin.mixins.json"), """
                {
                  "required": true,
                  "minVersion": "0.8",
                  "package": "com.example.mymod.mixin",
                  "mixins": ["UserAddedMixin"]
                }
                """);

        Map<String, ScanResult.MixinInfo> mixins = new LinkedHashMap<>();
        mixins.put("com.example.mymod.mixin.AutoDiscovered",
                new ScanResult.MixinInfo("mixins", List.of("net.minecraft.A")));

        Path out = tempDir.resolve("out");
        MixinConfigGenerator.generate("mymod", mixins, resources, out);

        JsonObject config = readJson(out.resolve("mymod.com_example_mymod_mixin.mixins.json"));
        // Both entries present, alphabetically sorted.
        assertEquals(2, config.getAsJsonArray("mixins").size());
        assertEquals("AutoDiscovered", config.getAsJsonArray("mixins").get(0).getAsString());
        assertEquals("UserAddedMixin", config.getAsJsonArray("mixins").get(1).getAsString());
    }

    @Test
    void mixinInPackageWithoutMixinSegmentIsSkipped() throws IOException {
        Map<String, ScanResult.MixinInfo> mixins = new LinkedHashMap<>();
        mixins.put("com.example.mymod.SomeRandomMixin",
                new ScanResult.MixinInfo("mixins", List.of("X")));
        mixins.put("com.example.mymod.mixin.RealMixin",
                new ScanResult.MixinInfo("mixins", List.of("Y")));

        Path out = tempDir.resolve("out");
        List<String> written = MixinConfigGenerator.generate("mymod", mixins, null, out);
        assertEquals(1, written.size(), "Only the mixin in a *.mixin.* package gets a config file");
        JsonObject config = readJson(out.resolve("mymod.com_example_mymod_mixin.mixins.json"));
        // Only RealMixin appears; SomeRandomMixin was silently skipped.
        assertEquals(1, config.getAsJsonArray("mixins").size());
        assertEquals("RealMixin", config.getAsJsonArray("mixins").get(0).getAsString());
    }

    @Test
    void multiplePackagesProduceMultipleFiles() throws IOException {
        Map<String, ScanResult.MixinInfo> mixins = new LinkedHashMap<>();
        mixins.put("com.example.mymod.mixin.CommonMixin",
                new ScanResult.MixinInfo("mixins", List.of("X")));
        mixins.put("com.example.mymod.mixin.client.ClientMixin",
                new ScanResult.MixinInfo("client", List.of("Y")));

        Path out = tempDir.resolve("out");
        List<String> written = MixinConfigGenerator.generate("mymod", mixins, null, out);
        assertEquals(2, written.size());
        assertTrue(written.contains("mymod.com_example_mymod_mixin.mixins.json"));
        assertTrue(written.contains("mymod.com_example_mymod_mixin_client.mixins.json"));
    }

    @Test
    void emptyInputProducesNoFiles() throws IOException {
        Path out = tempDir.resolve("out");
        List<String> written = MixinConfigGenerator.generate("mymod", Map.of(), null, out);
        assertTrue(written.isEmpty());
    }

    private static JsonObject readJson(Path file) throws IOException {
        JsonElement parsed = JsonParser.parseString(Files.readString(file));
        return parsed.getAsJsonObject();
    }
}
