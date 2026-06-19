package me.roundaround.allay.api.gametest;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a class as a two-process client+server integration game test. Discovered
 * by Allay's build-time bytecode scan (recorded in
 * {@code ScanResult#integrationGameTests}) and handed to the
 * {@code runIntegrationTests} launcher — NOT to {@code runClientGameTests}, so an
 * integration test never runs in the single-process client pass (where there is
 * no remote server to connect to) and a plain {@link ClientGameTest} never runs
 * in the integration pass.
 *
 * <p>Like {@link ClientGameTest}, the annotated class must have a public no-arg
 * constructor and implement {@code me.roundaround.trove.gametest.ClientTest}
 * (bundled via libBundle); its {@code runTest} receives a {@code ClientTestContext}.
 * The difference is the harness around it: {@code runIntegrationTests} boots a
 * real dedicated server (from {@code runServer}) in the background, and the test
 * joins it via {@code ClientTestContext.connectToRemoteServer()} — so it exercises
 * the dedicated-server code paths (permissions, networking over a real connection)
 * that a single-process client test cannot reach.
 *
 * <p>Runs against a real {@code Minecraft} client window, so the live run needs a
 * display. Retention is {@link RetentionPolicy#CLASS} (read off bytecode at build
 * time, never reflected at runtime) and the annotation is stripped from any
 * shipped JAR by {@code ApiAnnotationStripper}, exactly like {@link ClientGameTest}.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
public @interface IntegrationGameTest {
}
