package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.annotations.ProcessAnnotationsTask;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.game.FetchGameJarsTask;
import me.roundaround.allay.gamepatch.PatchGameJarForInjectionTask;
import org.gradle.api.Project;
import org.gradle.api.UnknownTaskException;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.file.FileCollection;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;

/**
 * Registers the {@code processAnnotations} task and gates it on the
 * {@link me.roundaround.allay.dsl.AnnotationsExtension AnnotationsExtension}
 * effective state — "Skipped if all annotation features disabled".
 *
 * <p>The task is always registered so {@code ./gradlew tasks --group Allay}
 * surfaces it consistently; in afterEvaluate it's disabled when no
 * annotation feature is on. Disabled tasks still appear in the task list
 * (with their "disabled" status), which is the right UX for a feature
 * toggle.
 *
 * <p>When the consumer opts into a bundled library, the
 * {@code libBundle} configuration's resolved files are wired onto the
 * task as {@code libraryBundleJars} so the scanner can fold the
 * library's interface-injection metadata into the consumer's manifest.
 * Same afterEvaluate dance + configuration lookup pattern that
 * {@link ResourcesConfigurator#wireLibraryBundleJars} uses for lang-merge
 * + mixin-config extraction.
 *
 * <p>The game JAR scanned for mixin env auto-detection is this
 * subproject's injection-patched MC JAR (see {@link PatchGameJarConfigurator}),
 * wired onto the task as {@code gameClientJar}. That JAR — unlike the raw
 * Mojang download — carries the loader's env-strip annotations
 * (Fabric {@code @Environment} / NeoForge + Forge {@code @OnlyIn}) on
 * side-specific game classes, which is exactly the signal
 * {@code ClassFileScanner} reads to bucket each mixin client/server/common.
 * {@code PatchGameJarConfigurator} registers {@code patchGameJarForInjection}
 * <em>after</em> this configurator in {@code AllayPlugin}'s chain, so the
 * lookup runs in {@code afterEvaluate}; it falls back to the raw root
 * {@code fetchGameJars} JAR (refinement then no-ops) when no patch task
 * exists — e.g. a {@code ProjectBuilder} unit-test project.
 */
public final class AnnotationsConfigurator implements Configurator {

    private final AllayProperties properties;

    public AnnotationsConfigurator(AllayProperties properties) {
        this.properties = properties;
    }

    @Override
    public void apply(Project project) {
        TaskProvider<ProcessAnnotationsTask> processAnnotations = project.getTasks().register(
                "processAnnotations", ProcessAnnotationsTask.class, task -> {
                    SourceSet main = project.getExtensions()
                            .getByType(JavaPluginExtension.class)
                            .getSourceSets()
                            .getByName(SourceSet.MAIN_SOURCE_SET_NAME);
                    task.getProjectClasses().from(main.getOutput().getClassesDirs());
                    task.getOutputFile().set(
                            project.getLayout().getBuildDirectory().file("allay/annotations/out.json"));
                    task.dependsOn(project.getTasks().named("compileJava"));
                });

        wireGameClientJar(project, processAnnotations);

        // AnnotationsExtension.isEnabled() applies the bidirectional propagation rules
        // (parent → children, all-children-off → parent), so this single check is enough.
        // afterEvaluate also handles library-bundle wiring — both
        // LibraryBundleConfigurator (which creates {libId}Bundle) and this
        // configurator use afterEvaluate; AllayPlugin orders LibraryBundleConfigurator
        // BEFORE AnnotationsConfigurator, and Gradle invokes afterEvaluate actions
        // in registration order, so by the time this action runs the bundle config
        // exists.
        project.afterEvaluate(p -> {
            AllayExtension extension = p.getExtensions().getByType(AllayExtension.class);
            if (!extension.getAnnotations().isEnabled()) {
                processAnnotations.configure(t -> t.setEnabled(false));
                return;
            }
            wireLibraryBundleJars(p, extension, processAnnotations);
        });
    }

    /**
     * Feed the {@code libBundle} configuration's resolved JARs onto
     * {@code processAnnotations} so the scanner picks up every bundled
     * library's interface-injection declarations. The scanner doesn't
     * need per-library identity — it walks the bytecode for the
     * {@code @InjectedInterface} / {@code @Mixin} pairs that surface
     * regardless of which library a class came from. No-op when:
     * <ul>
     *   <li>this project IS the library (a library doesn't bundle itself), or</li>
     *   <li>{@code libBundle} has no declared deps — empty bundle, no
     *       JARs to scan.</li>
     * </ul>
     */
    private void wireLibraryBundleJars(
            Project project,
            AllayExtension extension,
            TaskProvider<ProcessAnnotationsTask> processAnnotations) {
        if (extension.isLibraryMode()) {
            return;
        }
        Configuration bundle = project.getConfigurations().findByName(LibraryIdentity.BUNDLE_CONFIGURATION_NAME);
        if (bundle == null) {
            return;
        }
        FileCollection bundleFiles = bundle;
        processAnnotations.configure(task -> {
            task.getLibraryBundleJars().from(bundleFiles);
            task.dependsOn(bundleFiles);
        });
    }

    /**
     * Feed the game JAR that drives mixin env auto-detection onto
     * {@code processAnnotations}.
     *
     * <p>Prefers this subproject's {@code patchGameJarForInjection} output:
     * it's the actual compile-target MC JAR and — unlike the raw Mojang
     * download — carries the loader's env-strip annotations (Fabric
     * {@code @Environment} / NeoForge + Forge {@code @OnlyIn}) on side-specific
     * game classes. {@code PatchGameJarConfigurator} already selects the
     * correct per-loader annotated source, so consuming its output inherits
     * that for free and lights up the consensus rule in
     * {@link me.roundaround.allay.annotations.ClassFileScanner}.
     *
     * <p>Resolved in {@code afterEvaluate} because {@code PatchGameJarConfigurator}
     * registers the patch task <em>after</em> this configurator in
     * {@code AllayPlugin}'s chain. Falls back to the root {@code fetchGameJars}
     * raw JAR when no patch task exists (env refinement then no-ops, the prior
     * behavior) — matters for {@code ProjectBuilder} unit tests that apply
     * Allay without the game-artifact configurators.
     */
    private void wireGameClientJar(
            Project project,
            TaskProvider<ProcessAnnotationsTask> processAnnotations) {
        project.afterEvaluate(p -> {
            try {
                TaskProvider<PatchGameJarForInjectionTask> patchTask = p.getTasks()
                        .named("patchGameJarForInjection", PatchGameJarForInjectionTask.class);
                processAnnotations.configure(task -> task.getGameClientJar()
                        .set(patchTask.flatMap(PatchGameJarForInjectionTask::getPatchedJar)));
                return;
            } catch (UnknownTaskException ignored) {
                // No patch task on this project — fall through to the raw JAR.
            }
            try {
                TaskProvider<FetchGameJarsTask> fetchGameJars = p.getRootProject().getTasks()
                        .named("fetchGameJars", FetchGameJarsTask.class);
                processAnnotations.configure(task -> task.getGameClientJar()
                        .set(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile)));
            } catch (UnknownTaskException ignored) {
                // No game artifacts at all (ProjectBuilder unit test) — leave unset.
            }
        });
    }
}
