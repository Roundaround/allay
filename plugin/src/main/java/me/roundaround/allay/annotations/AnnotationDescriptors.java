package me.roundaround.allay.annotations;

/**
 * JVM type descriptors for the annotations the bytecode scanner looks for.
 * Kept in one place so the strings stay synchronized with the canonical
 * sources: Allay's own API jar (Phase 1), SpongePowered's mixin library,
 * and Fabric Loader.
 */
public final class AnnotationDescriptors {

    private AnnotationDescriptors() {
    }

    /** {@code me.roundaround.allay.api.Entrypoint} on TYPE/METHOD/FIELD. */
    public static final String ENTRYPOINT = "Lme/roundaround/allay/api/Entrypoint;";

    /** {@code me.roundaround.allay.api.MixinEnv} on TYPE — overrides auto-detected env. */
    public static final String MIXIN_ENV = "Lme/roundaround/allay/api/MixinEnv;";

    /** {@code me.roundaround.allay.api.InjectedInterface} on interface TYPEs. */
    public static final String INJECTED_INTERFACE = "Lme/roundaround/allay/api/InjectedInterface;";

    /** SpongePowered's {@code @Mixin} — the loader's own mixin annotation. */
    public static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";

    /** Fabric's {@code @Environment} — used during game-class env detection. */
    public static final String FABRIC_ENVIRONMENT = "Lnet/fabricmc/api/Environment;";

    /** Internal name of the {@code MixinEnv.Env} enum used in the override annotation. */
    public static final String MIXIN_ENV_ENUM_INTERNAL = "me/roundaround/allay/api/MixinEnv$Env";
}
