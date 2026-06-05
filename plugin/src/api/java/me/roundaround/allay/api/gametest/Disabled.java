package me.roundaround.allay.api.gametest;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Skips the annotated game-test class — the build-time analog of JUnit's
 * {@code @Disabled} / Jasmine's {@code xit}. A {@code @ClientGameTest} marked
 * {@code @Disabled} is dropped from {@code runClientGameTests}; a
 * {@code @ServerGameTest} marked {@code @Disabled} is dropped from
 * {@code runServerGameTests}. Use it to park a flaky or expensive test in source
 * (reviewable in diffs, unlike deleting it) while keeping the rest of the suite
 * running.
 *
 * <p>{@code @Disabled} also wins over {@link Only} on the same class. To force a
 * disabled test to run anyway without touching source, name it explicitly with
 * {@code -Pallay.gametest.tests=<name>} — the command-line filter overrides both
 * markers.
 *
 * <p>Like the other game-test markers this is {@link RetentionPolicy#CLASS} —
 * read off bytecode by Allay's build-time scan, never reflected at runtime — and
 * is stripped from any shipped JAR by {@code ApiAnnotationStripper}, so it never
 * reaches a mod manifest. Has no effect on a class that carries neither
 * {@code @ClientGameTest} nor {@code @ServerGameTest}.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
public @interface Disabled {
}
