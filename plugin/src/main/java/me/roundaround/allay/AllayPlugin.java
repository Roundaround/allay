package me.roundaround.allay;

import me.roundaround.allay.config.AnnotationsConfigurator;
import me.roundaround.allay.config.BootstrapConfigurator;
import me.roundaround.allay.config.CleanupConfigurator;
import me.roundaround.allay.config.CompilationConfigurator;
import me.roundaround.allay.config.Configurator;
import me.roundaround.allay.config.ConstantsConfigurator;
import me.roundaround.allay.config.CorePluginsConfigurator;
import me.roundaround.allay.config.DevWorldConfigurator;
import me.roundaround.allay.config.ExtensionsConfigurator;
import me.roundaround.allay.config.GameArtifactConfigurator;
import me.roundaround.allay.config.InterfaceInjectionsConfigurator;
import me.roundaround.allay.config.LibraryBundleConfigurator;
import me.roundaround.allay.config.ModHostingPublishingConfigurator;
import me.roundaround.allay.config.PublishingConfigurator;
import me.roundaround.allay.config.ResourcesConfigurator;
import me.roundaround.allay.config.RunConfigConfigurator;
import me.roundaround.allay.config.StandardTasksConfigurator;
import me.roundaround.allay.config.VariantsConfigurator;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Plugin;
import org.gradle.api.Project;

import java.util.List;

public class AllayPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        project.getLogger().lifecycle("Allay v{}", AllayVersion.read());

        // Register the loader-subproject bootstrap task BEFORE the disabled-mode
        // early return + the required-property validation so the typical
        // multi-loader umbrella project (which itself sets allay_disabled=true
        // and has no loader of its own) can still invoke
        // `bootstrapLoaderSubprojects` to scaffold its child loader dirs.
        new BootstrapConfigurator().apply(project);

        AllayProperties properties = AllayProperties.read(project);

        if (properties.allayDisabled.get()) {
            // Disabled subproject: apply java-library only so the IDE still treats this
            // as a valid Java project (source sets exist, the editor recognizes Java
            // files), then return without validating required properties or running any
            // configurator. Use case: a NeoForge subproject that's been temporarily
            // shelved while NeoForge catches up to the parent project's
            // minecraft_version. SPEC §3.2.
            project.getPluginManager().apply("java-library");
            project.getLogger().lifecycle(
                    "Allay disabled for this project (allay_disabled=true). "
                            + "Plugin applies java-library only; no Allay configurators run.");
            return;
        }

        properties.validateRequired();

        // Resolve the active loader once at apply time so every per-loader configurator
        // dispatches off the same instance and the failure on an unknown loader id
        // surfaces here (clear, single message) rather than later in some downstream
        // task's error path.
        LoaderProfile activeLoader = LoaderProfile.byId(properties.loader.get());

        List<Configurator> configurators = List.of(
                new CorePluginsConfigurator(properties),
                new ExtensionsConfigurator(),
                new CompilationConfigurator(properties, activeLoader),
                // GameArtifactConfigurator stays loader-agnostic — Mojang's artifact
                // pipeline doesn't depend on which loader the project targets.
                new GameArtifactConfigurator(properties),
                new RunConfigConfigurator(properties, activeLoader),
                new ConstantsConfigurator(properties),
                new AnnotationsConfigurator(),
                // LibraryBundleConfigurator must run BEFORE ResourcesConfigurator: both
                // use afterEvaluate, and Gradle invokes afterEvaluate actions in
                // registration order. ResourcesConfigurator's afterEvaluate looks up the
                // {libId}Bundle configuration to feed into populateModResources for
                // library lang merging — it has to exist by then.
                new LibraryBundleConfigurator(properties, activeLoader),
                // ResourcesConfigurator must run AFTER AnnotationsConfigurator so its
                // populateModResources can reference the processAnnotations task by name
                // when wiring its scanResultFile input.
                new ResourcesConfigurator(properties, activeLoader),
                new VariantsConfigurator(properties, activeLoader),
                new DevWorldConfigurator(),
                new InterfaceInjectionsConfigurator(activeLoader),
                // PublishingConfigurator runs LAST among the maven-publish wirings
                // so it sees the final state of jar/sourcesJar/shadowJar/variantJars
                // task wiring when it wires the publication's primary + additional
                // artifacts in afterEvaluate.
                new PublishingConfigurator(properties),
                // Mod-hosting publishing (Modrinth + CurseForge) runs after
                // PublishingConfigurator so it can also derive its primary artifact
                // from the same shadowJar/jar dispatch.
                new ModHostingPublishingConfigurator(properties, activeLoader),
                // Cleanup tasks — pure registration, no other state needed.
                new CleanupConfigurator(),
                // Standard-task reconfigurations (jar LICENSE + manifest, test
                // JUnit Platform + working dir). Last so it sees every other
                // configurator's task wiring already in place.
                new StandardTasksConfigurator(properties)
        );
        for (Configurator configurator : configurators) {
            configurator.apply(project);
        }

        project.afterEvaluate(p ->
                p.getLogger().lifecycle("RoundaLib (None)"));
    }
}
