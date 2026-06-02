package me.roundaround.allay.dsl;

import org.gradle.api.provider.Property;

/**
 * Toggles for the loader-neutral data-generation feature. Backs the
 * {@code allay { datagen { … } }} sub-block; the {@code runData} task that
 * {@link me.roundaround.allay.config.DatagenConfigurator} registers launches
 * vanilla {@code net.minecraft.data} (via trove-datagen's
 * {@code DatagenLauncher}) against every {@code @DataGen}-marked provider.
 *
 * <p>Managed-type pattern: both fields are abstract {@code Property} getters
 * with conventions set in the constructor, the same shape
 * {@link AnnotationsExtension.SubFeature} uses (no-arg constructor → Gradle's
 * class generator auto-implements the abstract getters).
 *
 * <ul>
 *   <li>{@link #getEnabled() enabled} — convention {@code true}. When false,
 *       {@code DatagenConfigurator} disables the {@code runData} task in
 *       afterEvaluate (the task stays registered, just disabled).</li>
 *   <li>{@link #getOutputDir() outputDir} — convention {@code "src/main/generated"},
 *       resolved against the project directory. Added as a {@code main}
 *       resources srcDir so committed generated assets get packaged.</li>
 * </ul>
 */
public abstract class DatagenExtension {

    public DatagenExtension() {
        getEnabled().convention(true);
        getOutputDir().convention("src/main/generated");
    }

    public abstract Property<Boolean> getEnabled();

    public abstract Property<String> getOutputDir();

    /**
     * AL-001-style DSL hoist. Wires this extension's managed Properties to
     * default to {@code parent}'s via {@link Property#convention} so a
     * per-loader subproject under an umbrella inherits the umbrella's
     * {@code datagen { … }} declaration without re-stating it. Each
     * subproject can still override either field with {@code .set(...)}.
     */
    public void inheritFrom(DatagenExtension parent) {
        getEnabled().convention(parent.getEnabled());
        getOutputDir().convention(parent.getOutputDir());
    }
}
