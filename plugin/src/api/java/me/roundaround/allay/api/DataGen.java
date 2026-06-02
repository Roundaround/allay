package me.roundaround.allay.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a class as a data-generation provider. Discovered by Allay's build-time
 * bytecode scan (recorded in ScanResult#datagenProviders) and handed to the
 * loader-neutral {@code runData} launcher; it is NEVER emitted into the runtime
 * mod manifest. The annotated class must have a public no-arg constructor and
 * implement {@code me.roundaround.trove.datagen.AllayDataGenerator} (provided by
 * the trove-datagen library, bundled via libBundle).
 *
 * <p>Retention is {@link RetentionPolicy#CLASS} (read off bytecode, never at
 * runtime) and the annotation is stripped from the shipped JAR by
 * ApiAnnotationStripper, exactly like {@code @Entrypoint} / {@code @InjectedInterface}.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
public @interface DataGen {
}
