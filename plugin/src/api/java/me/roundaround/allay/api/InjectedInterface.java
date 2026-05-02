package me.roundaround.allay.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an interface as a candidate for interface injection. The set of
 * target classes is derived from the {@code @Mixin} classes that implement
 * this interface; Allay merges the resolved pairs into
 * {@code custom["loom:injected_interfaces"]} of the mod manifest.
 *
 * <p>Although the annotation target is {@link ElementType#TYPE}, applying it
 * to anything other than an interface is unsupported.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
public @interface InjectedInterface {
}
