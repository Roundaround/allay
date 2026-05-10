package me.roundaround.allay.annotations;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanResultTest {

    @Test
    void emptyHasNoEntries() {
        ScanResult empty = ScanResult.empty();
        assertTrue(empty.entrypoints().isEmpty());
        assertTrue(empty.mixins().isEmpty());
        assertTrue(empty.injectedInterfaces().isEmpty());
        assertTrue(empty.modAnnotations().isEmpty());
        assertTrue(empty.allMixinTargets().isEmpty());
    }

    @Test
    void threeArgConstructorDefaultsModAnnotationsToEmpty() {
        // Pre-existing call sites that supply only the original three
        // fields must remain compilable and produce an empty modAnnotations
        // map so they don't accidentally trip the FML-side validator.
        ScanResult result = new ScanResult(Map.of(), Map.of(), Map.of());
        assertTrue(result.modAnnotations().isEmpty());
    }

    @Test
    void modAnnotationsRoundTripThroughGson() {
        Map<String, String> mods = new LinkedHashMap<>();
        mods.put("com.example.NeoForgeMod", "examplemod");
        ScanResult original = new ScanResult(Map.of(), Map.of(), Map.of(), mods);

        Gson gson = new Gson();
        ScanResult roundTripped = gson.fromJson(gson.toJson(original), ScanResult.class);
        assertEquals(original.modAnnotations(), roundTripped.modAnnotations());
    }

    @Test
    void allMixinTargetsUnionsAcrossEveryMixin() {
        Map<String, ScanResult.MixinInfo> mixins = new LinkedHashMap<>();
        mixins.put("com.example.PlayerMixin", new ScanResult.MixinInfo("mixins",
                List.of("net.minecraft.world.entity.player.Player")));
        mixins.put("com.example.ClientMixin", new ScanResult.MixinInfo("client",
                List.of("net.minecraft.client.Minecraft", "net.minecraft.client.gui.Gui")));

        ScanResult result = new ScanResult(Map.of(), mixins, Map.of());
        assertEquals(Set.of(
                        "net.minecraft.world.entity.player.Player",
                        "net.minecraft.client.Minecraft",
                        "net.minecraft.client.gui.Gui"),
                result.allMixinTargets());
    }

    @Test
    void roundTripsThroughGson() {
        Map<String, List<String>> entrypoints = new LinkedHashMap<>();
        entrypoints.put("main", List.of("com.example.MyMod"));
        entrypoints.put("client", List.of("com.example.MyModClient", "com.example.Entry::clientInit"));

        Map<String, ScanResult.MixinInfo> mixins = new LinkedHashMap<>();
        mixins.put("com.example.mixin.PlayerMixin",
                new ScanResult.MixinInfo("mixins", List.of("net.minecraft.world.entity.player.Player")));

        Map<String, List<String>> injected = new LinkedHashMap<>();
        injected.put("com.example.HasCustomName",
                List.of("net.minecraft.world.entity.player.Player",
                        "net.minecraft.world.entity.decoration.ArmorStand"));

        ScanResult original = new ScanResult(entrypoints, mixins, injected);

        Gson gson = new Gson();
        String json = gson.toJson(original);
        ScanResult roundTripped = gson.fromJson(json, ScanResult.class);

        assertEquals(original.entrypoints(), roundTripped.entrypoints());
        assertEquals(original.mixins().keySet(), roundTripped.mixins().keySet());
        assertEquals(original.mixins().get("com.example.mixin.PlayerMixin").env(),
                roundTripped.mixins().get("com.example.mixin.PlayerMixin").env());
        assertEquals(original.mixins().get("com.example.mixin.PlayerMixin").targets(),
                roundTripped.mixins().get("com.example.mixin.PlayerMixin").targets());
        assertEquals(original.injectedInterfaces(), roundTripped.injectedInterfaces());
    }
}
