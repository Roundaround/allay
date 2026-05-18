package me.roundaround.allay.config;

import me.roundaround.allay.injections.UpdateInterfaceInjectionsTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;

import java.io.File;

/**
 * Registers {@link UpdateInterfaceInjectionsTask} (SPEC §5.13). Source
 * roots and resources dir come from the main source set; loader id and
 * manifest path come from the active {@link LoaderProfile}.
 *
 * <p>The task is registered unconditionally — it's developer-invoked,
 * has no caching contract, and disabling it for non-bundling or
 * library-mode projects would just hide a useful tool. All four
 * supported loaders (Fabric, NeoForge, Forge, Quilt) write the resolved
 * entries via their respective source-manifest updaters; the only path
 * that warn-and-skips is an unknown loader id.
 */
public final class InterfaceInjectionsConfigurator implements Configurator {

    private final LoaderProfile activeLoader;

    public InterfaceInjectionsConfigurator(LoaderProfile activeLoader) {
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        project.getTasks().register(
                "updateInterfaceInjections", UpdateInterfaceInjectionsTask.class, task -> {
                    JavaPluginExtension javaExt =
                            project.getExtensions().getByType(JavaPluginExtension.class);
                    SourceSet main =
                            javaExt.getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME);

                    // Lazy provider: project.provider(...) defers source-dir resolution
                    // until task execution. The main source set's srcDirs may have
                    // additions registered AFTER this configurator runs (e.g. Phase 7's
                    // generateConstants and Phase 11b's generateBundleInfo each add a
                    // srcDir later); we want those generated dirs included if they
                    // somehow gain @InjectedInterface, though they normally shouldn't.
                    task.getSourceRoots().from(project.provider(main.getJava()::getSrcDirs));

                    main.getResources().getSrcDirs().stream()
                            .filter(File::isDirectory)
                            .findFirst()
                            .ifPresent(dir -> task.getProjectResourcesDir().set(dir));

                    task.getLoaderId().set(activeLoader.id());
                    task.getModManifestPath().set(activeLoader.modManifestPath());
                });
    }
}
