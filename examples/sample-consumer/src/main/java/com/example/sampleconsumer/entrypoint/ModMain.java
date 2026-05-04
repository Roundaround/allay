package com.example.sampleconsumer.entrypoint;

import me.roundaround.allay.api.Entrypoint;

/**
 * Demo {@code @Entrypoint(MAIN)} (SPEC §7.1). The
 * {@code processAnnotations} scanner picks this up and emits an
 * {@code entrypoints.main} entry in the patched fabric.mod.json.
 *
 * <p>NeoForge / Forge skip entrypoint emission entirely (those loaders
 * use {@code @Mod}-annotated classes discovered by FML at runtime;
 * Allay's entrypoint output has no analog in their manifests).
 */
@Entrypoint(Entrypoint.MAIN)
public final class ModMain {

    public ModMain() {
        // Real mod init would go here. Allay's contract is that the no-arg
        // constructor is the entry point on Fabric.
    }
}
