package com.example.compatcanary.neoforge;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;

/**
 * NeoForge's mod entry. The TOML manifest patcher requires exactly one
 * {@code @Mod} class whose value matches {@code mod_id}, so the canary
 * can't build on NeoForge without it.
 */
@Mod("compatcanary")
public final class CanaryMod {

    public CanaryMod(IEventBus modBus, ModContainer container) {
    }
}
