package me.roundaround.allay.api.gametest;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Focuses the game-test run on the annotated test class — the build-time analog
 * of Jasmine's {@code it.only}. When ANY {@code @ClientGameTest} on the run's
 * side carries {@code @Only}, {@code runClientGameTests} runs ONLY the focused client
 * tests and skips the rest; likewise {@code @Only} on a {@code @ServerGameTest}
 * focuses {@code runServerGameTests}. Focus is scoped per side — the two run tasks are
 * independent — so focusing a client test does not affect the server run and
 * vice-versa.
 *
 * <p>Intended as a transient development aid: drop it on the one slow test you're
 * iterating on so the rest of the (slow, real-window) suite is skipped, then
 * remove it before committing. For an ad-hoc, no-source-edit alternative pass
 * {@code -Pallay.gametest.tests=<name>} on the Gradle command line, which takes
 * precedence over {@code @Only} / {@link Disabled} entirely.
 *
 * <p>If a class carries both {@code @Only} and {@link Disabled}, {@code @Disabled}
 * wins (the class is skipped). Like the other game-test markers this is
 * {@link RetentionPolicy#CLASS} — read off bytecode by Allay's build-time scan,
 * never reflected at runtime — and is stripped from any shipped JAR by
 * {@code ApiAnnotationStripper}, so it never reaches a mod manifest. Has no
 * effect on a class that carries neither {@code @ClientGameTest} nor
 * {@code @ServerGameTest}.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
public @interface Only {
}
