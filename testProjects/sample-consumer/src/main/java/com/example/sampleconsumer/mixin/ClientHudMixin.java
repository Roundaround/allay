package com.example.sampleconsumer.mixin;

import me.roundaround.allay.api.MixinEnv;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Demo of {@code @MixinEnv(CLIENT)}. The
 * {@code processAnnotations} scanner picks up the explicit override
 * and slots this mixin under the {@code "client"} bucket of the
 * generated {@code .mixins.json} regardless of what the target's own
 * {@code @Environment} marker says.
 *
 * <p>Without the override, the scanner would walk the target's
 * loader-side {@code @Environment} markers. This file shows the override
 * path is the only thing needed to pin a mixin to a side.
 */
@Mixin(com.example.sampleconsumer.placeholder.GameClientHud.class)
@MixinEnv(MixinEnv.Env.CLIENT)
public abstract class ClientHudMixin {
    // Real client-side mixin code goes here.
}
