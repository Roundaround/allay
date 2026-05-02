package me.roundaround.allay.game;

import java.util.Map;

/**
 * Mojang asset index JSON. Maps logical asset paths
 * (e.g. {@code "minecraft/sounds/random/click.ogg"}) to a hash + size; the
 * actual blobs live under {@code {gameCache}/assets/objects/{prefix}/{hash}}.
 */
public record AssetIndex(Map<String, AssetObject> objects) {

    public record AssetObject(String hash, long size) {
    }
}
