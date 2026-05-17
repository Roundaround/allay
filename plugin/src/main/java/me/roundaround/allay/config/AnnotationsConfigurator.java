package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.annotations.ProcessAnnotationsTask;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.LibraryExtension;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.game.FetchGameJarsTask;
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
 * effective state (SPEC §5.6, §6 — "Skipped if all annotation features
 * disabled").
 *
 * <p>The task is always registered so {@code ./gradlew tasks --group Allay}
 * surfaces it consistently; in afterEvaluate it's disabled when no
 * annotation feature is on. Disabled tasks still appear in the task list
 * (with their "disabled" status), which is the right UX for a feature
 * toggle.
 *
 * <p>AL-018: when the consumer opts into a bundled library, the
 * {@code {libId}Bundle} configuration's resolved files are wired onto
 * the task as {@code libraryBundleJars} so the scanner can fold the
 * library's interface-injection metadata into the consumer's manifest.
 * Same afterEvaluate dance + configuration lookup pattern that
 * {@link ResourcesConfigurator#wireLibraryBundleJars} uses for lang-merge
 * + mixin-config extraction.
 *
 * <p>AL-017: the game client JAR resolved by {@code fetchGameJars} on the
 * root project (see {@link GameArtifactConfigurator}) is wired onto the
 * task as {@code gameClientJar} at apply time — {@code GameArtifactConfigurator}
 * registers earlier in the configurator chain in {@code AllayPlugin}, so
 * the task always exists by the time this runs. The cross-project
 * task-provider wiring (per-loader {@code :fabric:processAnnotations}
 * pulling the root project's {@code fetchGameJars} output) is a standard
 * Gradle pattern and doesn't need an afterEvaluate fence.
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
        // afterEvaluate also handles AL-018 library-bundle wiring — both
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
     * AL-018: feed the {@code {libId}Bundle} configuration's resolved
     * JARs onto {@code processAnnotations} so the scanner picks up the
     * library's interface-injection declarations. No-op when:
     * <ul>
     *   <li>the project doesn't have a {@code library_id} set,</li>
     *   <li>{@link LibraryExtension#isActive} returns false (no version,
     *       or library mode is on — a library project doesn't bundle
     *       itself), or</li>
     *   <li>the {@code {libId}Bundle} configuration is missing (would be
     *       a programmer error in {@link LibraryBundleConfigurator}, not
     *       a user-actionable error — log and skip).</li>
     * </ul>
     */
    private void wireLibraryBundleJars(
            Project project,
            AllayExtension extension,
            TaskProvider<ProcessAnnotationsTask> processAnnotations) {
        LibraryExtension library = extension.getLibrary();
        String libraryId = properties.libraryId.getOrNull();
        if (libraryId == null || libraryId.isBlank() || !library.isActive(libraryId)) {
            return;
        }
        if (extension.isConfiguredForLibrary()) {
            return;
        }
        LibraryIdentity identity = LibraryIdentity.parse(libraryId);
        Configuration bundle = project.getConfigurations().findByName(identity.bundleConfigurationName());
        if (bundle == null) {
            project.getLogger().warn(
                    "Allay AL-018: library is active but bundle configuration '{}' is missing — "
                            + "library interface-injection scan will skip.",
                    identity.bundleConfigurationName());
            return;
        }
        FileCollection bundleFiles = bundle;
        processAnnotations.configure(task -> {
            task.getLibraryBundleJars().from(bundleFiles);
            task.dependsOn(bundleFiles);
        });
    }

    /**
     * AL-017: thread the root project's {@code fetchGameJars} output into the
     * task's {@code gameClientJar} input so the env-refinement pass has the
     * Minecraft client JAR to scan. {@code GameArtifactConfigurator} hoists
     * the fetch task onto the root project (so multi-loader builds share one
     * download); the cross-project wiring via {@code flatMap} is a standard
     * Gradle pattern. {@code fetchGameJars} registers earlier in
     * {@code AllayPlugin}'s configurator list, so {@code findByName} on the
     * root's tasks should always hit; the {@link UnknownTaskException} guard
     * is defensive (and matters for unit tests that apply Allay to a
     * {@code ProjectBuilder} project without the artifact configurator).
     */
    private void wireGameClientJar(
            Project project,
            TaskProvider<ProcessAnnotationsTask> processAnnotations) {
        TaskProvider<FetchGameJarsTask> fetchGameJars;
        try {
            fetchGameJars = project.getRootProject().getTasks()
                    .named("fetchGameJars", FetchGameJarsTask.class);
        } catch (UnknownTaskException ex) {
            return;
        }
        processAnnotations.configure(task ->
                task.getGameClientJar().set(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile)));
    }
}
