package me.roundaround.allay.dsl;

import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;

/**
 * DSL block for declaring a dependency on the shared RoundaLib library
 * (SPEC §4.1). Library is "active" only when {@link #getVersion()} is
 * present + non-blank AND {@link #getModules()} is non-empty. Default is
 * inactive — consumers must opt in.
 *
 * <p>{@link #getLocal()} drives Maven Local consultation in §5.2 with an
 * exclusive content filter restricted to the library's modules; setting it
 * does NOT widen Maven Local visibility for unrelated dependencies.
 */
public abstract class LibraryExtension {

    /**
     * Library version (without the {@code +game-version} suffix). A value
     * ending in {@code -SNAPSHOT} is treated as a snapshot when forming
     * dependency strings.
     */
    public abstract Property<String> getVersion();

    /**
     * When {@code true}, Maven Local is consulted exclusively for this
     * library's modules. Default {@code false}.
     */
    public abstract Property<Boolean> getLocal();

    /**
     * The set of opt-in modules. Transitively expanded via
     * {@link LibModule#expandIds(java.util.Set)}.
     */
    public abstract SetProperty<LibModule> getModules();

    public boolean isActive() {
        return getVersion().isPresent()
                && !getVersion().get().isBlank()
                && !getModules().get().isEmpty();
    }
}
