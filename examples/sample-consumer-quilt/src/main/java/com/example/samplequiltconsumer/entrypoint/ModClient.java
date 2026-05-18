package com.example.samplequiltconsumer.entrypoint;

import me.roundaround.allay.api.Entrypoint;

/**
 * Client-side entrypoint — emitted as {@code entrypoints.client} under
 * {@code quilt_loader.entrypoints} in the patched quilt.mod.json.
 * Bare class (see {@link ModMain} for why no loader interface is
 * implemented in this minimal fixture).
 */
@Entrypoint(Entrypoint.CLIENT)
public final class ModClient {

    public ModClient() {
        // Real client-side init goes here.
    }
}
