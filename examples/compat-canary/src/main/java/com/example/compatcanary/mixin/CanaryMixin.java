package com.example.compatcanary.mixin;

import com.example.compatcanary.placeholder.CanaryTarget;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Present so the mixin half of the resource pipeline actually runs:
 * {@code processAnnotations} discovers it, {@code populateModResources}
 * generates {@code compatcanary.mixins.json}, and the manifest patcher
 * folds that filename into the loader's own manifest.
 *
 * <p>{@code org.spongepowered.asm.mixin} is the one loader-supplied
 * symbol in {@code src/main} — all three loaders put sponge-mixin on the
 * compile classpath, so this class compiles unchanged on each.
 */
@Mixin(CanaryTarget.class)
public abstract class CanaryMixin {
}
