package com.example.compatcanary.forge;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * Forge's mod entry. Same requirement as NeoForge's, but Forge never
 * converged on the {@code (IEventBus, ModContainer)} constructor — its
 * loader resolves {@code (FMLJavaModLoadingContext)} or no-arg.
 */
@Mod("compatcanary")
public final class CanaryMod {

    public CanaryMod(FMLJavaModLoadingContext context) {
    }
}
