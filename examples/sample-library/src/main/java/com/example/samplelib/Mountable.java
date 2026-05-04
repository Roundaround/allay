package com.example.samplelib;

import me.roundaround.allay.api.InjectedInterface;

/**
 * Sample interface this library injects into game classes via the
 * {@code @InjectedInterface} annotation.
 *
 * <p>Library consumers gain {@code Mountable} as a structural parent
 * of the game classes their mixins target. The {@code updateInterfaceInjections}
 * task scans library + consumer sources to resolve which game classes
 * end up with which interfaces.
 */
@InjectedInterface
public interface Mountable {

    /** Mount whatever's calling {@link #mount()}. Game-class-level structural addition. */
    void mount();
}
