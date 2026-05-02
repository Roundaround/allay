package me.roundaround.allay.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Overrides Allay's auto-detected execution environment for a mixin class.
 * Only meaningful when the loader's own {@code @Mixin} annotation is also
 * present on the same class.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
public @interface MixinEnv {
    enum Env {
        COMMON,
        CLIENT,
        SERVER
    }

    Env value();
}
