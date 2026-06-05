package me.roundaround.allay.api.gametest;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a class as an end-to-end client game test. Discovered by Allay's
 * build-time bytecode scan (recorded in {@code ScanResult#clientGameTests}) and
 * handed to the {@code runClientGameTests} launcher via a system property; it is
 * NEVER emitted into the runtime mod manifest. The annotated class must have a
 * public no-arg constructor and implement
 * {@code me.roundaround.trove.gametest.ClientGameTest} (provided by the
 * trove-gametest library, bundled via libBundle), whose {@code runTest} method
 * receives a {@code ClientTestContext} that drives the live client — create a
 * world, look / move / mine / fly, click buttons, assert stats.
 *
 * <p>Unlike a server {@link ServerGameTest}, a client test runs against a real
 * {@code Minecraft} client window (an actual OpenGL context). The launcher runs
 * each discovered class sequentially on a dedicated test thread that marshals
 * its actions onto the client render thread; see trove-gametest for the
 * threading contract.
 *
 * <p>Retention is {@link RetentionPolicy#CLASS} (read off bytecode at build
 * time, never reflected at runtime — the launcher loads classes by the FQNs the
 * scan recorded, exactly like the {@code @DataGen} / {@code runData} path), and
 * the annotation is stripped from any shipped JAR by {@code ApiAnnotationStripper}
 * like {@code @Entrypoint} / {@code @DataGen}.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
public @interface ClientGameTest {
}
