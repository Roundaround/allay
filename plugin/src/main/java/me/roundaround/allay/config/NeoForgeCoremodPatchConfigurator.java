package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.gamepatch.StripNeoForgeCoremodsTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.tasks.TaskProvider;

import java.io.File;
import java.util.Set;

/**
 * Register the {@code :stripNeoForgeCoremods} task that produces a
 * coremod-disabled copy of {@code neoforge-{version}-universal.jar} for
 * {@code runClient} / {@code runServer} to use in place of the original.
 * NeoForge only — no-ops for every other loader.
 *
 * <p>See {@link StripNeoForgeCoremodsTask}'s class javadoc for the
 * underlying mismatch this works around.
 *
 * <h2>Opt-out</h2>
 *
 * The strip is on by default because the alternative is a hard crash
 * during {@code Bootstrap.bootStrap} that prevents {@code runClient}
 * from launching at all. Set
 * {@code allay_neoforge_strip_coremods=false} in
 * {@code gradle.properties} to skip task registration and let
 * {@code runClient} consume the unmodified NeoForge JAR — useful for
 * debugging coremod interactions or testing replacement coremod
 * pipelines.
 *
 * <p>{@link me.roundaround.allay.config.RunConfigConfigurator} looks up
 * the task by name when wiring the JavaExec classpath swap; the constant
 * lives here (the task's producer) so a refactor that moves the
 * registration automatically updates both sides.
 */
public final class NeoForgeCoremodPatchConfigurator implements Configurator {

    /**
     * Task name {@link RunConfigConfigurator} looks up to retrieve this
     * configurator's patched neoforge-universal JAR.
     */
    public static final String STRIP_NEOFORGE_COREMODS_TASK = "stripNeoForgeCoremods";

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public NeoForgeCoremodPatchConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        if (activeLoader != LoaderProfile.NEOFORGE) {
            return;
        }
        if (!properties.neoforgeStripCoremods.get()) {
            project.getLogger().lifecycle(
                    "Allay: skipping NeoForge coremod strip (allay_neoforge_strip_coremods=false). "
                            + "runClient will hit the Mojang Structure.settings access mismatch.");
            return;
        }

        String loaderVersion = properties.resolvedLoaderVersion().get();
        // NeoForge's coord doesn't actually take a MC segment, so this
        // is a no-op for the active loader; using loaderMcSegment here
        // keeps the call shape consistent with the Forge counterpart.
        String coord = activeLoader.launcherCoordinate(loaderVersion, properties.loaderMcSegment.get());

        // Detached configuration to resolve the neoforge-universal JAR
        // file without polluting any visible bucket — same shape
        // CompilationConfigurator uses to read the userdev jar's
        // config.json. transitive=false so we get exactly one file
        // (the universal jar); the loader's transitive deps are wired
        // separately via addNeoForgeForgeUserdevLibraries.
        DependencyHandler dependencies = project.getDependencies();
        Configuration neoForgeResolver = project.getConfigurations()
                .detachedConfiguration(dependencies.create(coord));
        neoForgeResolver.setTransitive(false);

        // The patched-jar output lives under .gradle/allay/loader/ so it
        // sits alongside other per-loader-subproject cached artifacts
        // (patchClientJarForLaunch puts its runtime-client.jar under
        // .gradle/allay/game/...). Naming preserves the original filename
        // so anything that sniffs the JAR by name (NeoForge's own
        // diagnostic paths log JAR filenames) sees an unsurprising value.
        String fileName = "neoforge-" + loaderVersion + "-universal.jar";
        File outDir = new File(project.getProjectDir(), ".gradle/allay/loader");
        File outJar = new File(outDir, fileName);

        project.getTasks().register(
                STRIP_NEOFORGE_COREMODS_TASK, StripNeoForgeCoremodsTask.class, task -> {
                    task.getNeoForgeUniversalJar().fileProvider(project.provider(() -> {
                        Set<File> files = neoForgeResolver.getFiles();
                        if (files.isEmpty()) {
                            throw new IllegalStateException(
                                    "Allay: NeoForge universal jar resolution returned no files for "
                                            + coord + " — check loader_version + Maven repos.");
                        }
                        return files.iterator().next();
                    }));
                    task.getPatchedJar().fileValue(outJar);
                });
    }
}
