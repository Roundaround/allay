package me.roundaround.allay.config;

import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

/**
 * Build-wide lock every game-test launch takes ({@code maxParallelUsages = 1}).
 * Each loader's dedicated server binds the same port and each client wants the
 * display, so a multi-loader {@code ./gradlew runServerGameTests} under
 * {@code org.gradle.parallel} must run the loaders one after another.
 */
public abstract class GameTestLaunchLock implements BuildService<BuildServiceParameters.None> {
    static final String NAME = "allayGameTestLaunchLock";
}
