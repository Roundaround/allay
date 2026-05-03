package me.roundaround.allay;

import me.roundaround.allay.config.AnnotationsConfigurator;
import me.roundaround.allay.config.CompilationConfigurator;
import me.roundaround.allay.config.Configurator;
import me.roundaround.allay.config.ConstantsConfigurator;
import me.roundaround.allay.config.CorePluginsConfigurator;
import me.roundaround.allay.config.ExtensionsConfigurator;
import me.roundaround.allay.config.GameArtifactConfigurator;
import me.roundaround.allay.config.RunConfigConfigurator;
import org.gradle.api.Plugin;
import org.gradle.api.Project;

import java.util.List;

public class AllayPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        project.getLogger().lifecycle("Allay v{}", AllayVersion.read());

        AllayProperties properties = AllayProperties.read(project);
        properties.validateRequired();

        List<Configurator> configurators = List.of(
                new CorePluginsConfigurator(properties),
                new ExtensionsConfigurator(),
                new CompilationConfigurator(properties),
                new GameArtifactConfigurator(properties),
                new RunConfigConfigurator(properties),
                new ConstantsConfigurator(properties),
                new AnnotationsConfigurator()
        );
        for (Configurator configurator : configurators) {
            configurator.apply(project);
        }

        project.afterEvaluate(p ->
                p.getLogger().lifecycle("RoundaLib (None)"));
    }
}
