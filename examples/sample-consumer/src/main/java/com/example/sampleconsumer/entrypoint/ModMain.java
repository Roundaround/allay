package com.example.sampleconsumer.entrypoint;

import me.roundaround.allay.api.Entrypoint;
import net.fabricmc.api.ModInitializer;

/**
 * Demo {@code @Entrypoint(MAIN)} (SPEC §7.1). The
 * {@code processAnnotations} scanner picks this up and emits an
 * {@code entrypoints.main} entry in the patched fabric.mod.json.
 *
 * <p>The {@code implements ModInitializer} clause is the loader-side
 * half of the contract — Fabric Loader instantiates the annotated class
 * via its no-arg constructor and then casts to {@code ModInitializer}
 * before calling {@link #onInitialize()}. See the
 * {@link Entrypoint @Entrypoint} javadoc for the full per-slot
 * interface table.
 *
 * <p>NeoForge / Forge skip entrypoint emission entirely (those loaders
 * use {@code @Mod}-annotated classes discovered by FML at runtime;
 * Allay's entrypoint output has no analog in their manifests).
 */
@Entrypoint(Entrypoint.MAIN)
public final class ModMain implements ModInitializer {

    @Override
    public void onInitialize() {
        // Real mod init goes here.
    }
}
