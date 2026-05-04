package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import org.gradle.api.Project;
import org.gradle.api.tasks.bundling.Jar;
import org.gradle.api.tasks.testing.Test;

import java.io.File;

/**
 * Standard-task reconfigurations from SPEC §6's reconfiguration table
 * that aren't already owned by another configurator. Two items live
 * here:
 *
 * <ul>
 *   <li>{@code jar} — adds the root {@code LICENSE} as
 *       {@code LICENSE_{modId}} and stamps the {@code Allay-Plugin-Version}
 *       manifest attribute. Always applied; the parallel disable-in-
 *       bundling-mode step lives in
 *       {@link LibraryBundleConfigurator} (which also configures
 *       {@code shadowJar} with its own LICENSE + plugin-version
 *       handling, so the bundling-mode artifact still carries them).</li>
 *   <li>{@code test} — switched to JUnit Platform with working dir
 *       {@code {projectDir}/run/} when {@code init_loader_testing=true}.
 *       Both per-loader testing harnesses Allay wires
 *       ({@code fabric-loader-junit} for Fabric, NeoForge/Forge's
 *       {@code testframework}) run on the JUnit Platform engine, so the
 *       single switch covers all of them.</li>
 * </ul>
 *
 * <p>Other reconfigurations from SPEC §6 are owned by the configurator
 * that has the relevant task wiring already:
 * {@link ResourcesConfigurator} for {@code processResources},
 * {@link LibraryBundleConfigurator} for {@code assemble} (depends on
 * {@code shadowJar} when bundling) + {@code jar} disable,
 * {@link VariantsConfigurator} for {@code assemble}'s {@code variantJars}
 * dep, {@link ConstantsConfigurator} + {@link LibraryBundleConfigurator}
 * for {@code compileJava}'s lazy {@code srcDir} on the generated
 * sources tasks.
 */
public final class StandardTasksConfigurator implements Configurator {

    private final AllayProperties properties;

    public StandardTasksConfigurator(AllayProperties properties) {
        this.properties = properties;
    }

    @Override
    public void apply(Project project) {
        configureJar(project);
        configureTest(project);
    }

    private static void configureJar(Project project) {
        project.getTasks().named("jar", Jar.class, task -> {
            // Bundle the root LICENSE under LICENSE_{modId} per SPEC §6. Use a
            // closure-over-file pattern so the rename function is recomputed at
            // task-execution time — archivesName might still be set after this
            // configurator runs (CompilationConfigurator owns it, but a consumer
            // could re-set it in their own afterEvaluate block).
            task.from(new File(project.getRootDir(), "LICENSE"),
                    copySpec -> copySpec.rename(name ->
                            "LICENSE_" + project.getExtensions()
                                    .getByType(org.gradle.api.plugins.BasePluginExtension.class)
                                    .getArchivesName().get()));

            task.getManifest().getAttributes().put(
                    "Allay-Plugin-Version", AllayVersion.read());
        });
    }

    private void configureTest(Project project) {
        project.getTasks().named("test", Test.class, task -> {
            // Read init_loader_testing inside the configuration action so the
            // value materializes lazily from the property — keeps configuration
            // cache happy.
            if (!properties.initLoaderTesting.get()) {
                return;
            }
            task.useJUnitPlatform();
            // run/ is the dev working dir prepareDevWorld initializes
            // (SPEC §5.11). Tests that need a Minecraft-shaped runtime — the
            // loader JUnit harnesses do — expect this layout.
            task.setWorkingDir(new File(project.getProjectDir(), "run"));
        });
    }
}
