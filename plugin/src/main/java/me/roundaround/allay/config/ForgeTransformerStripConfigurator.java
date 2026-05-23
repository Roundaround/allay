package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.gamepatch.StripForgeTransformersTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.tasks.TaskProvider;

import java.io.File;
import java.util.Set;

/**
 * Register the {@code :stripForgeTransformers} task that produces a
 * transformer-disabled copy of {@code forge-transformers-{version}.jar}
 * for {@code runClient} / {@code runServer} to use in place of the
 * original. Forge only — no-ops for every other loader.
 *
 * <p>See {@link StripForgeTransformersTask}'s class javadoc for the
 * underlying mismatch this works around.
 *
 * <h2>Structural twin of {@link NeoForgeCoremodPatchConfigurator}</h2>
 *
 * Same shape, different artifact + opt-out flag. The dependencies are
 * resolved via a detached configuration carrying the
 * {@code net.minecraftforge:forge-transformers:{version}} coordinate
 * (matches the launcher version because Forge publishes them under the
 * same release vector). {@link RunConfigConfigurator} looks the task
 * up by the constant {@link #STRIP_FORGE_TRANSFORMERS_TASK} when
 * wiring the JavaExec classpath swap.
 *
 * <h2>Opt-out</h2>
 *
 * On by default because the alternative is a hard crash during MC's
 * {@code Bootstrap.bootStrap}. Set
 * {@code allay_forge_strip_transformers=false} in
 * {@code gradle.properties} to skip task registration and let
 * {@code runClient} consume the unmodified Forge JAR — useful for
 * debugging transformer interactions or testing replacement pipelines.
 */
public final class ForgeTransformerStripConfigurator implements Configurator {

    /**
     * Task name {@link RunConfigConfigurator} looks up to retrieve this
     * configurator's patched forge-transformers JAR.
     */
    public static final String STRIP_FORGE_TRANSFORMERS_TASK = "stripForgeTransformers";

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public ForgeTransformerStripConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        if (activeLoader != LoaderProfile.FORGE) {
            return;
        }
        if (!properties.forgeStripTransformers.get()) {
            project.getLogger().lifecycle(
                    "Allay: skipping Forge transformer strip (allay_forge_strip_transformers=false). "
                            + "runClient will hit the Mojang field-access mismatch in "
                            + "Bootstrap.bootStrap.");
            return;
        }

        // forge-transformers is published under the
        // {mcVersion}-{loaderVersion} vector — Forge's launcher uses
        // the same prefix scheme (see `LoaderProfile.FORGE.launcherCoordinate`),
        // and the userdev libraries list (read by
        // `CompilationConfigurator.addNeoForgeForgeUserdevLibraries`
        // from `config.json`'s `libraries[]` array) puts the
        // transformers JAR on `runtimeOnly` under the same combined
        // version. The Maven coord and the resolved filename both
        // carry the full string, e.g.
        // `net.minecraftforge:forge-transformers:26.1-62.0.9` →
        // `forge-transformers-26.1-62.0.9.jar`.
        String fullVersion = properties.minecraftVersion.get() + "-"
                + properties.resolvedLoaderVersion().get();
        String coord = "net.minecraftforge:forge-transformers:" + fullVersion;

        // Detached configuration to resolve the transformers JAR file
        // without polluting any visible bucket — same shape
        // `NeoForgeCoremodPatchConfigurator` uses for the
        // neoforge-universal JAR.
        DependencyHandler dependencies = project.getDependencies();
        Configuration resolver = project.getConfigurations()
                .detachedConfiguration(dependencies.create(coord));
        resolver.setTransitive(false);

        // The patched-jar output lives under .gradle/allay/loader/
        // alongside other per-loader-subproject cached artifacts (the
        // Forge client-extra rename, NeoForge's patched universal jar).
        // Naming preserves the original filename so anything that sniffs
        // the JAR by name sees an unsurprising value.
        String fileName = "forge-transformers-" + fullVersion + ".jar";
        File outDir = new File(project.getProjectDir(), ".gradle/allay/loader");
        File outJar = new File(outDir, fileName);

        project.getTasks().register(
                STRIP_FORGE_TRANSFORMERS_TASK, StripForgeTransformersTask.class, task -> {
                    task.getForgeTransformersJar().fileProvider(project.provider(() -> {
                        Set<File> files = resolver.getFiles();
                        if (files.isEmpty()) {
                            throw new IllegalStateException(
                                    "Allay: Forge transformers jar resolution returned no files for "
                                            + coord + " — check loader_version + Maven repos.");
                        }
                        return files.iterator().next();
                    }));
                    task.getPatchedJar().fileValue(outJar);
                });
    }
}
