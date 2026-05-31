package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import me.roundaround.allay.annotations.ApiAnnotationStripper;
import me.roundaround.allay.dsl.AllayExtension;
import org.gradle.api.Project;
import org.gradle.api.plugins.BasePluginExtension;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.bundling.Jar;
import org.gradle.api.tasks.testing.Test;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;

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
 * {@link ConstantsConfigurator} + {@link LibraryBundleConfigurator} for
 * {@code compileJava}'s lazy {@code srcDir} on the generated sources
 * tasks.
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
        configureApiAnnotationStrip(project);
    }

    /**
     * Strip Allay's build-time-only API annotations from the plain {@code jar}
     * artifact (SPEC §5.6). Only wired for a real consumer mod: a bundling
     * consumer ships {@code shadowJar} instead (its strip lives in
     * {@link LibraryBundleConfigurator}, and the plain {@code jar} is disabled
     * so this {@code doLast} would never run anyway), while a library /
     * loader-neutral project must KEEP {@code @InjectedInterface} for a
     * downstream consumer to scan — see {@link ApiAnnotationStripper}.
     *
     * <p>Gated in {@code afterEvaluate} because {@code isLibraryMode()} reads
     * DSL state that's only final after the build script body runs;
     * {@code loaderNeutral} comes from {@code gradle.properties} and is stable
     * earlier, but checking both in one place keeps the consumer-mode test in
     * a single spot.
     */
    private void configureApiAnnotationStrip(Project project) {
        project.afterEvaluate(p -> {
            AllayExtension extension = p.getExtensions().getByType(AllayExtension.class);
            if (extension.isLibraryMode() || properties.loaderNeutral.get()) {
                return;
            }
            p.getTasks().named("jar", Jar.class, task -> task.doLast("stripApiAnnotations", action -> {
                try {
                    int n = ApiAnnotationStripper.stripFromJar(
                            task.getArchiveFile().get().getAsFile().toPath());
                    if (n > 0) {
                        task.getLogger().info(
                                "Stripped Allay build-time annotations from {} class(es)", n);
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException("Failed to strip Allay API annotations from JAR", e);
                }
            }));
        });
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
