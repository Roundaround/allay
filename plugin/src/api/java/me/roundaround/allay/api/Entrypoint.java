package me.roundaround.allay.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Registers the annotated element as a loader entrypoint of the named slot.
 * Discovered by Allay's bytecode scan at build time and merged into the mod
 * manifest's entrypoints map.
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
