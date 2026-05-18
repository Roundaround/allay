package com.example.samplequiltconsumer.mixin;

import me.roundaround.allay.api.MixinEnv;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Demo of {@code @MixinEnv(CLIENT)} (SPEC §7.2). The
 * {@code processAnnotations} scanner picks up the explicit override
 * and slots this mixin under the {@code "client"} bucket of the
 * generated {@code .mixins.json} regardless of what the target's own
 * {@code @Environment} marker says.
 */
@Mixin(com.example.samplequiltconsumer.placeholder.GameClientHud.class)
@MixinEnv(MixinEnv.Env.CLIENT)
public abstract class ClientHudMixin {
    // Real client-side mixin code goes here.
}
