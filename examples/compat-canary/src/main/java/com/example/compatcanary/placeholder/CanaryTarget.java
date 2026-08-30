package com.example.compatcanary.placeholder;

/**
 * Stand-in for a Minecraft class, so {@link
 * com.example.compatcanary.mixin.CanaryMixin} has something to target.
 *
 * <p>Targeting a real game class would couple the canary to Minecraft's
 * API surface, and this project has to compile against every supported
 * Minecraft version — a rename in any one of them would fail the matrix
 * for a reason that has nothing to do with Allay's derivations. The
 * resource pipeline can't tell the difference: the mixin is discovered,
 * a mixin config is generated, and the manifest gains its entry either
 * way.
 */
public class CanaryTarget {

    public void tick() {
    }
}
