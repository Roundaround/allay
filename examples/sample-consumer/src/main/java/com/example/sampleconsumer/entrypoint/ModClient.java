package com.example.sampleconsumer.entrypoint;

import me.roundaround.allay.api.Entrypoint;
import net.fabricmc.api.ClientModInitializer;

/**
 * Client-side entrypoint — emitted as {@code entrypoints.client}.
 * Fabric Loader casts the instance to {@code ClientModInitializer}
 * after no-arg construction; init logic belongs in
 * {@link #onInitializeClient()}, not the constructor.
 */
@Entrypoint(Entrypoint.CLIENT)
public final class ModClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        // Real client-side init goes here.
    }
}
