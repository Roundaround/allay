package com.example.samplequiltconsumer;

import me.roundaround.allay.api.InjectedInterface;

/**
 * Demo of {@code @InjectedInterface} (SPEC §7.3). The
 * {@code updateInterfaceInjections} task scans this file + every
 * {@code @Mixin} that declares {@code implements Mountable} and writes
 * the resulting target → interfaces map into the source mod manifest.
 * For Quilt that's
 * {@link me.roundaround.allay.injections.QuiltSourceManifestUpdater}'s
 * inline {@code quilt_loader.injected_interfaces} block (mirrors
 * Fabric's {@code custom.loom:injected_interfaces} shape but nested
 * under {@code quilt_loader} instead of {@code custom}).
 */
@InjectedInterface
public interface Mountable {

    void mount();

    boolean isMounted();
}
