package me.roundaround.allay.api.gametest;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a class as a holder of headless server game tests. Discovered by
 * Allay's build-time bytecode scan (recorded in {@code ScanResult#serverGameTests})
 * and handed to the {@code runServerGameTests} launcher via a program argument; it is
 * NEVER emitted into the runtime mod manifest. The annotated class is registered
 * with vanilla's {@code GameTestRegistry} by the trove-gametest
 * {@code ServerTestLauncher}, which then runs every method the holder declares
 * with vanilla's method-level {@code net.minecraft.gametest.framework.GameTest}
 * inside a headless {@code GameTestServer} (no window).
 *
 * <p>Named {@code ServerGameTest} rather than {@code GameTest} deliberately, so a
 * consumer's test file can {@code import} both this class-level marker AND
 * vanilla's method-level {@code @GameTest} without a name clash. Use trove-gametest's
 * {@code TroveGameTestHelper} conveniences (mock players, stat assertions) inside
 * the test methods.
 *
 * <p>Retention is {@link RetentionPolicy#CLASS} (read off bytecode at build time;
 * the launcher loads the holder by the FQN the scan recorded, exactly like the
 * {@code @DataGen} / {@code runData} path) and the annotation is stripped from any
 * shipped JAR by {@code ApiAnnotationStripper} like {@code @Entrypoint} /
 * {@code @DataGen}.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
public @interface ServerGameTest {
}
