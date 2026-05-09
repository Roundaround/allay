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
 * <p>NeoForge and Forge ignore the entrypoints registry entirely — those
 * loaders use {@code @Mod}-annotated classes for mod discovery and have no
 * analog in their manifests. Annotating a class with {@code @Entrypoint}
 * when targeting an FML loader is harmless (the manifest patcher writes a
 * no-op entry the loader never reads) but it's noise — the FML-side entry
 * point is whatever {@code @Mod}-annotated class lives in that loader's
 * source tree.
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
