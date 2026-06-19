package me.roundaround.allay.annotations;

/**
 * JVM type descriptors for the annotations the bytecode scanner looks for.
 * Kept in one place so the strings stay synchronized with the canonical
 * sources: Allay's own API jar, SpongePowered's mixin library,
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

    /**
     * {@code me.roundaround.allay.api.DataGen} on TYPEs — marks a data-generation
     * provider. Recorded in {@link ScanResult#datagenProviders()} for the
     * loader-neutral {@code runData} launcher; never written to the mod manifest
     * and stripped from the shipped JAR by {@link ApiAnnotationStripper}.
     */
    public static final String DATAGEN = "Lme/roundaround/allay/api/DataGen;";

    /**
     * {@code me.roundaround.allay.api.gametest.ClientGameTest} on TYPEs — marks an
     * end-to-end client game test. Recorded in
     * {@link ScanResult#clientGameTests()} for the {@code runClientGameTests}
     * launcher; never written to the mod manifest and stripped from any shipped
     * JAR by {@link ApiAnnotationStripper}.
     */
    public static final String CLIENT_GAME_TEST = "Lme/roundaround/allay/api/gametest/ClientGameTest;";

    /**
     * {@code me.roundaround.allay.api.gametest.ServerGameTest} on TYPEs — marks a holder
     * of headless server game tests. Recorded in
     * {@link ScanResult#serverGameTests()} for the {@code runServerGameTests} launcher;
     * never written to the mod manifest and stripped from any shipped JAR by
     * {@link ApiAnnotationStripper}.
     */
    public static final String SERVER_GAME_TEST = "Lme/roundaround/allay/api/gametest/ServerGameTest;";

    /**
     * {@code me.roundaround.allay.api.gametest.IntegrationGameTest} on TYPEs — marks a
     * two-process client+server integration test. Recorded in
     * {@link ScanResult#integrationGameTests()} for the {@code runIntegrationTests}
     * launcher (not {@code runClientGameTests}); never written to the mod manifest and
     * stripped from any shipped JAR by {@link ApiAnnotationStripper}.
     */
    public static final String INTEGRATION_GAME_TEST = "Lme/roundaround/allay/api/gametest/IntegrationGameTest;";

    /**
     * {@code me.roundaround.allay.api.gametest.Only} on a game-test TYPE — focuses the
     * run on the marked test(s). Recorded in {@link ScanResult#onlyGameTests()}
     * and applied by {@code GameTestConfigurator} when it builds the
     * {@code trove.gametest.tests} list; never written to the mod manifest and
     * stripped from any shipped JAR by {@link ApiAnnotationStripper}.
     */
    public static final String ONLY = "Lme/roundaround/allay/api/gametest/Only;";

    /**
     * {@code me.roundaround.allay.api.gametest.Disabled} on a game-test TYPE — skips the
     * marked test. Recorded in {@link ScanResult#disabledGameTests()} and applied
     * by {@code GameTestConfigurator}; never written to the mod manifest and
     * stripped from any shipped JAR by {@link ApiAnnotationStripper}.
     */
    public static final String DISABLED = "Lme/roundaround/allay/api/gametest/Disabled;";

    /** SpongePowered's {@code @Mixin} — the loader's own mixin annotation. */
    public static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";

    /** Fabric's {@code @Environment} — used during game-class env detection. */
    public static final String FABRIC_ENVIRONMENT = "Lnet/fabricmc/api/Environment;";

    /** Internal name of Fabric's {@code EnvType} enum used by {@code @Environment#value}. */
    public static final String FABRIC_ENV_TYPE_ENUM_INTERNAL = "net/fabricmc/api/EnvType";

    /** NeoForge's {@code @OnlyIn} — env-strip marker on the NeoForge userdev JAR. */
    public static final String NEOFORGE_ONLY_IN = "Lnet/neoforged/api/distmarker/OnlyIn;";

    /** Internal name of NeoForge's {@code Dist} enum used by {@code @OnlyIn#value}. */
    public static final String NEOFORGE_DIST_ENUM_INTERNAL = "net/neoforged/api/distmarker/Dist";

    /** Forge's {@code @OnlyIn} — same role as NeoForge's, different package. */
    public static final String FORGE_ONLY_IN = "Lnet/minecraftforge/api/distmarker/OnlyIn;";

    /** Internal name of Forge's {@code Dist} enum used by {@code @OnlyIn#value}. */
    public static final String FORGE_DIST_ENUM_INTERNAL = "net/minecraftforge/api/distmarker/Dist";

    /**
     * NeoForge's {@code @Mod} — FML's class-discovery marker on NeoForge.
     * The scanner treats it as the loader-side equivalent of
     * {@code @Entrypoint(MAIN)}: NeoForge has no manifest-level entrypoint
     * registry, so {@code @Mod} *is* the registration. The TOML patcher
     * also reads the recorded value to validate it matches the configured
     * {@code mod_id}.
     */
    public static final String NEOFORGE_MOD = "Lnet/neoforged/fml/common/Mod;";

    /** Forge's {@code @Mod} — same role as NeoForge's, different package. */
    public static final String FORGE_MOD = "Lnet/minecraftforge/fml/common/Mod;";

    /** Internal name of the {@code MixinEnv.Env} enum used in the override annotation. */
    public static final String MIXIN_ENV_ENUM_INTERNAL = "me/roundaround/allay/api/MixinEnv$Env";
}
