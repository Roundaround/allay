package me.roundaround.allay.game;

import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;

import java.io.File;

/**
 * The Fabric game jar a consumer should see: the line-mapped jar when
 * {@code genPatchedGameSources} / {@code allaySetup} has produced it, else the
 * plain stitch-merged jar. Decided when the provider is queried (task
 * execution, or IDE sync), never at configuration time, so the swap is
 * configuration-cache clean and a fresh clone builds without ever decompiling.
 *
 * <p>Deliberately not a {@code map} over the merge task's output: Gradle
 * refuses to query a mapped task output before the task ran, which is exactly
 * what an IDE sync does. Callers add the merge task with {@code builtBy} /
 * {@code dependsOn} instead.
 */
public final class FabricGameJar {
    private FabricGameJar() {
    }

    public static Provider<File> preferLinemapped(ProviderFactory providers, File plainJar, File linemappedJar) {
        return providers.provider(() -> linemappedJar.isFile() ? linemappedJar : plainJar);
    }
}
