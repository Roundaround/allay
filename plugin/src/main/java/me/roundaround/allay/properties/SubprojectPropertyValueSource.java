package me.roundaround.allay.properties;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Configuration-cache-friendly reader for a single key out of a subproject's
 * {@code gradle.properties}.
 *
 * <p>{@code ProviderFactory.gradleProperty(name)} only resolves against
 * <em>Gradle properties</em> — root {@code gradle.properties},
 * {@code ~/.gradle/gradle.properties}, {@code -P} CLI flags,
 * {@code org.gradle.project.<name>}/{@code ORG_GRADLE_PROJECT_<name>}.
 * A subproject's own {@code gradle.properties} loads into the subproject's
 * <em>project properties</em> ({@code Project.findProperty}), but never
 * appears on the {@code gradleProperty} search path. Multi-subproject
 * library layouts (e.g. one Allay subproject per (module × loader) pair)
 * therefore can't carry per-subproject {@code mod_id} / {@code loader_version}
 * unless the plugin reads the subproject file itself.
 *
 * <p>This {@link ValueSource} is the CC-safe equivalent of
 * {@code Project.findProperty}: Gradle re-runs {@link #obtain()} when its
 * declared inputs change, the subproject's {@code gradle.properties} is
 * fingerprinted as a build input via {@link Params#getPropertiesFile()},
 * and editing the file invalidates the configuration-cache entry cleanly.
 *
 * <p>Returns {@code null} when the file doesn't exist or the key isn't
 * present — callers wrap this with {@code .orElse(...)} to apply
 * fallbacks (typically: try root {@code gradle.properties} first, fall
 * back to the subproject file).
 */
public abstract class SubprojectPropertyValueSource
        implements ValueSource<String, SubprojectPropertyValueSource.Params> {

    public interface Params extends ValueSourceParameters {

        /**
         * Path to the subproject's {@code gradle.properties} file. Marked
         * {@link PathSensitive} + {@link Optional} — the file may not
         * exist (e.g. a fresh subproject without local overrides), in
         * which case {@link #obtain()} returns {@code null}.
         */
        @PathSensitive(PathSensitivity.RELATIVE)
        @Optional
        RegularFileProperty getPropertiesFile();

        Property<String> getPropertyName();
    }

    @Nullable
    @Override
    public String obtain() {
        File file = getParameters().getPropertiesFile().getAsFile().getOrNull();
        if (file == null || !file.isFile()) {
            return null;
        }
        Properties properties = new Properties();
        try (InputStream in = new FileInputStream(file)) {
            properties.load(in);
        } catch (IOException e) {
            // Silent failure → null. The caller's .orElse(...) chain decides
            // what to do; throwing here would block builds whose root file
            // already supplies every required value.
            return null;
        }
        return properties.getProperty(getParameters().getPropertyName().get());
    }
}
