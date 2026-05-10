package me.roundaround.allay.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Registers the annotated element as a loader entrypoint of the named slot.
 * Discovered by Allay's bytecode scan at build time and merged into the mod
 * manifest's entrypoints map.
 *
 * <p>Allay handles the manifest-emission half of the contract — the loader-
 * side interface implementation is the consumer's responsibility. Fabric /
 * Quilt's class-form entrypoint mechanism ({@code EntrypointStorage
 * .getEntrypoints(String key, Class<T> type)}) instantiates the annotated
 * class via its public no-arg constructor AND THEN casts the instance to
 * the slot's expected interface type before invoking the interface method.
 * A class that doesn't {@code implement} the corresponding interface throws
 * {@link ClassCastException} at lookup time and the entrypoint never runs;
 * put init logic in the interface method, not the constructor.
 *
 * <ul>
 *   <li>{@link #MAIN} → {@code net.fabricmc.api.ModInitializer.onInitialize()}</li>
 *   <li>{@link #CLIENT} → {@code net.fabricmc.api.ClientModInitializer.onInitializeClient()}</li>
 *   <li>{@link #SERVER} → {@code net.fabricmc.api.DedicatedServerModInitializer.onInitializeServer()}
 *       (dedicated-server-only — does not fire for the integrated server inside the client)</li>
 *   <li>{@link #PRE_LAUNCH} → {@code net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint.onPreLaunch()}</li>
 *   <li>{@link #MOD_MENU} → {@code com.terraformersmc.modmenu.api.ModMenuApi}
 *       (when the consumer opts into ModMenu via {@code mod_menu_version} in
 *       gradle.properties; ModMenu's own interface, not a Fabric Loader one)</li>
 * </ul>
 *
 * <p>NeoForge and Forge have no manifest-level entrypoint registry —
 * FML discovers mod entry points by class-scanning for {@code @Mod} at
 * runtime. Allay therefore treats {@code @Mod} itself as the FML
 * equivalent of {@code @Entrypoint(MAIN)}: the bytecode scanner records
 * every {@code @Mod} class it finds, folds the class FQN into the
 * {@code main} entrypoint bucket so {@code processAnnotations}'s reporting
 * matches the Fabric path, and the TOML manifest patcher validates that
 * exactly one such class exists with a value matching {@code mod_id}
 * (failing the build with an actionable message otherwise). The
 * {@code @Mod} annotation is owned by FML and Allay can't synthesize it
 * post-compile — the consumer's NeoForge/Forge source tree must still
 * carry a real {@code @Mod}-annotated class. Writing {@code @Entrypoint(MAIN)}
 * on the same class is allowed but redundant; the other slots
 * ({@code CLIENT}, {@code SERVER}, {@code PRE_LAUNCH}, {@code MOD_MENU})
 * are Fabric/Quilt concepts and have no FML manifest analog — wire those
 * loaders' lifecycle hooks (e.g. {@code FMLClientSetupEvent}) directly
 * inside the {@code @Mod} class.
 */
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.FIELD})
@Retention(RetentionPolicy.CLASS)
public @interface Entrypoint {
    String MAIN = "main";
    String CLIENT = "client";
    String SERVER = "server";
    String PRE_LAUNCH = "preLaunch";
    String MOD_MENU = "modmenu";

    String value();
}
