package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.dsl.AllayExtension;
import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;

import java.io.File;

/**
 * Auto-attaches a shared {@code common/} source directory to per-loader
 * subprojects under an Allay umbrella. When the umbrella's project
 * directory contains {@code {commonSourcesDir}/src/main/java} or
 * {@code {commonSourcesDir}/src/main/resources}, those trees are added
 * to the loader subproject's main source set — eliminating the
 * boilerplate {@code sourceSets.main.get().java.srcDir(…)} lines every
 * multi-loader consumer used to write by hand.
 *
 * <p>The directory name defaults to {@code "common"} via the
 * {@link AllayExtension#getCommonSourcesDir()} convention. Override on
 * the umbrella's {@code allay { … }} block to use a different name, or
 * set to {@code ""} to disable auto-detection entirely.
 *
 * <p>Detection is existence-based: if neither subdirectory exists on
 * disk, no source roots are added and the build behaves identically to
 * before this configurator existed. This makes it safe to apply
 * unconditionally for all per-loader subprojects.
 */
public final class CommonSourcesConfigurator implements Configurator {

    public CommonSourcesConfigurator() {
    }

    @Override
    public void apply(Project project) {
        Project parent = project.getParent();
        if (parent == null) {
            return;
        }

        AllayExtension parentExtension = parent.getExtensions().findByType(AllayExtension.class);
        if (parentExtension == null) {
            return;
        }

        AllayProperties parentProps = AllayProperties.read(parent);
        if (parentProps.loaderVersion.isPresent() || parent.getSubprojects().isEmpty()) {
            return;
        }

        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);
        File parentDir = parent.getProjectDir();

        project.afterEvaluate(p -> {
            String dirName = extension.getCommonSourcesDir().getOrElse("");
            if (dirName.isEmpty()) {
                return;
            }

            File commonRoot = new File(parentDir, dirName);
            File javaSrc = new File(commonRoot, "src/main/java");
            File resourcesSrc = new File(commonRoot, "src/main/resources");

            if (!javaSrc.isDirectory() && !resourcesSrc.isDirectory()) {
                return;
            }

            SourceSet main = p.getExtensions()
                    .getByType(JavaPluginExtension.class)
                    .getSourceSets()
                    .getByName(SourceSet.MAIN_SOURCE_SET_NAME);

            if (javaSrc.isDirectory()) {
                main.getJava().srcDir(javaSrc);
            }
            if (resourcesSrc.isDirectory()) {
                main.getResources().srcDir(resourcesSrc);
            }

            p.getLogger().lifecycle(
                    "Common sources: attached {}/{} to main source set",
                    dirName, javaSrc.isDirectory() && resourcesSrc.isDirectory()
                            ? "src/main/{java,resources}"
                            : javaSrc.isDirectory() ? "src/main/java" : "src/main/resources");
        });
    }
}
