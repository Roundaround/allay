package com.example.trovetest.client;

import me.roundaround.allay.api.Entrypoint;
import me.roundaround.trove.client.gui.screen.ConfigScreen;

// Anchors the config-gui and gui modules on the consumer's compile graph
// so Shadow has to relocate everything the screen drags in. The actual
// screen wiring (which ModConfig to open) is out of scope for B7 — this
// is a bundling-pipeline smoke test, not a runnable mod.
@Entrypoint(Entrypoint.CLIENT)
public final class ConfigScreenOpener {
    public ConfigScreenOpener() {
        // Suppress "unused class" by referencing the screen type.
        Class<?> screen = ConfigScreen.class;
        if (screen == null) {
            throw new IllegalStateException("ConfigScreen unavailable");
        }
    }
}
