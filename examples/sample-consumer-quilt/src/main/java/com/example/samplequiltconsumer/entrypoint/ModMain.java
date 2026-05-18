package com.example.samplequiltconsumer.entrypoint;

import me.roundaround.allay.api.Entrypoint;

/**
 * Demo {@code @Entrypoint(MAIN)} (SPEC §7.1). The
 * {@code processAnnotations} scanner picks this up and emits an
 * {@code entrypoints.main} entry under {@code quilt_loader.entrypoints}
 * in the patched quilt.mod.json.
 *
 * <p>Unlike the Fabric sibling sample, this class does NOT implement
 * a loader-side init interface — Quilt's native interfaces live under
 * {@code org.quiltmc.qsl.base.api.entrypoint.*} (QSL) and Fabric's
 * {@code net.fabricmc.api.ModInitializer} flows in via Quilted Fabric
 * API (QFAPI) when {@code fabric_version} is set. Neither QSL nor
 * QFAPI is on the classpath in this minimal fixture, so the class
 * stays bare; the patcher contract is exercised on the annotation
 * alone.
 */
@Entrypoint(Entrypoint.MAIN)
public final class ModMain {

    public ModMain() {
        // Real mod init goes here.
    }
}
