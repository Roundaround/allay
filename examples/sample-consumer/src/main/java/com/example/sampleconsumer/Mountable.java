package com.example.sampleconsumer;

import me.roundaround.allay.api.InjectedInterface;

/**
 * Demo of {@code @InjectedInterface} (SPEC §7.3). The
 * {@code updateInterfaceInjections} task scans this file + every
 * {@code @Mixin} that declares {@code implements Mountable} and writes
 * the resulting target → interfaces map into the source mod manifest
 * (Fabric: {@code custom.loom:injected_interfaces}; NeoForge/Forge: a
 * sidecar JSON referenced from {@code interfaceInjections} on the
 * {@code [[mods]]} entry).
 */
@InjectedInterface
public interface Mountable {

    void mount();

    boolean isMounted();
}
