package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import org.gradle.api.Project;
import org.gradle.api.plugins.BasePluginExtension;
import org.gradle.api.provider.Provider;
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
        // Hoist the Provider<String> + LICENSE File OUT of the named lambda
        // so the rename action only captures CC-serializable values
        // (Provider<String>, File). Capturing `project` would put a
        // DefaultProject into the task's CopySpec chain, which CC rejects:
        //   "cannot serialize object of type DefaultProject … as these are
        //    not supported with the configuration cache."
        Provider<String> archivesName = project.getExtensions()
                .getByType(BasePluginExtension.class)
                .getArchivesName();
        File licenseFile = new File(project.getRootDir(), "LICENSE");

        project.getTasks().named("jar", Jar.class, task -> {
            // Bundle the root LICENSE under LICENSE_{modId} per SPEC §6. The
            // rename closure reads archivesName.get() at task-execution time
            // so a consumer's afterEvaluate re-set still wins.
            task.from(licenseFile, copySpec -> copySpec.rename(name ->
                    "LICENSE_" + archivesName.get()));

            task.getManifest().getAttributes().put(
                    "Allay-Plugin-Version", AllayVersion.read());
        });
    }

    private void configureTest(Project project) {
        // Hoist the working-dir File out of the named lambda for the same
        // CC-discipline reason as configureJar above. Property lookups
        // capture nothing project-shaped — they read from final fields on
        // the AllayProperties record.
        File runDir = new File(project.getProjectDir(), "run");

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
            task.setWorkingDir(runDir);
        });
    }
}
