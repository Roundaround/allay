package com.example.trovetest;

import me.roundaround.allay.api.Entrypoint;
import me.roundaround.trove.Trove;
import me.roundaround.trove.config.ConfigPath;
import me.roundaround.trove.config.option.IntConfigOption;
import me.roundaround.trove.network.TrovePacketCodecs;
import me.roundaround.trove.observable.Subject;
import me.roundaround.trove.util.PathAccessor;

// Touches a public type from each requested-or-transitive Trove module
// (config-gui's surface is exercised in client-only code below) so the
// Shadow relocation step is forced to walk every module's class graph.
@Entrypoint(Entrypoint.MAIN)
public final class ModMain {
    public ModMain() {
        Trove.LOGGER.info("trovetest bootstrap; gameDir={}", PathAccessor.get().getGameDir());

        Subject<Integer> ticks = Subject.of(0);
        ticks.subscribe(t -> Trove.LOGGER.debug("tick {}", t));

        IntConfigOption maxEntities = IntConfigOption.builder(ConfigPath.of("limits", "max_entities"))
                .setDefaultValue(256)
                .build();
        Trove.LOGGER.info("default max_entities = {}", maxEntities.getDefaultValue());

        // Reference TrovePacketCodecs to anchor the network module on the
        // class graph. The codec table is just constants; touching the
        // class loader is enough.
        Trove.LOGGER.info("network codecs class = {}", TrovePacketCodecs.class.getName());
    }
}
