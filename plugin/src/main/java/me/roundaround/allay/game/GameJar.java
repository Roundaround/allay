package me.roundaround.allay.game;

import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Which Minecraft jar a consumer should see: the line-mapped jar when
 * {@code genPatchedGameSources} / {@code allaySetup} has produced it, else the
 * plain merged jar. A fresh clone builds without ever decompiling.
 *
 * <p>{@link #preferLinemapped} is a {@link ValueSource}: the configuration
 * cache records which jar was chosen and re-checks it on the next build, so
 * an entry stored before the line-mapped jar existed is invalidated once it
 * appears (a plain {@code providers.provider} would be frozen for the entry's
 * lifetime). Deliberately not a {@code map} over the merge task's output
 * either: Gradle refuses to query a mapped task output before the task ran,
 * which is exactly what an IDE sync does. Callers add the merge task with
 * {@code builtBy} / {@code dependsOn} instead.
 */
public final class GameJar {
    private GameJar() {
    }

    public static Provider<File> preferLinemapped(ProviderFactory providers, File plainJar, File linemappedJar) {
        return providers.of(LinemappedOrPlain.class, spec -> spec.parameters(params -> {
            params.getPlainJar().set(plainJar);
            params.getLinemappedJar().set(linemappedJar);
        }));
    }

    public abstract static class LinemappedOrPlain implements ValueSource<File, LinemappedOrPlain.Params> {
        public interface Params extends ValueSourceParameters {
            Property<File> getPlainJar();

            Property<File> getLinemappedJar();
        }

        @Override
        public File obtain() {
            File linemapped = getParameters().getLinemappedJar().get();
            return linemapped.isFile() ? linemapped : getParameters().getPlainJar().get();
        }
    }

    /**
     * The IDE-facing view of a loader install's launch classpath: every entry
     * that is a Minecraft jar (the vanilla jar, Forge's binpatched client jar)
     * is replaced by the line-mapped joined jar once it exists, collapsing
     * duplicates. The install's own jars carry Mojang line numbers and no
     * sources, so IntelliJ would import them as a second, sourceless Minecraft
     * library; the joined jar has the same classes with sources beside it.
     * Only the {@code runtimeOnly} dependency goes through this — the loader's
     * real launch keeps the real jars.
     */
    public static List<File> withLinemappedMinecraft(List<File> classpath, Set<File> minecraftJars, File linemappedJar) {
        if (!linemappedJar.isFile()) {
            return classpath;
        }
        List<File> result = new ArrayList<>(classpath.size());
        for (File entry : classpath) {
            File mapped = minecraftJars.contains(entry) ? linemappedJar : entry;
            if (!result.contains(mapped)) {
                result.add(mapped);
            }
        }
        return result;
    }
}
