package com.example.compatcanary.fabric;

import me.roundaround.allay.api.Entrypoint;
import net.fabricmc.api.ModInitializer;

/** Fabric's mod entry. Drives {@code entrypoints.main} in the emitted manifest. */
@Entrypoint(Entrypoint.MAIN)
public final class CanaryMain implements ModInitializer {

    @Override
    public void onInitialize() {
    }
}
