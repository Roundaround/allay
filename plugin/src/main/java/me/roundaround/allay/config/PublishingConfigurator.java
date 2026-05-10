package me.roundaround.allay.config;

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.Constants;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.LibraryExtension;
import me.roundaround.allay.dsl.VariantsExtension;
import me.roundaround.allay.publishing.OpenLocalMavenRepoTask;
import me.roundaround.allay.tasks.GenerateModuleMetadataAdapter;
import me.roundaround.allay.variants.VariantJarsTask;
import org.gradle.api.Project;
import org.gradle.api.artifacts.repositories.MavenArtifactRepository;
import org.gradle.api.artifacts.repositories.PasswordCredentials;
import org.gradle.api.publish.PublishingExtension;
import org.gradle.api.publish.maven.MavenPublication;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.Jar;

import java.io.File;

/**
 * Maven publishing wiring (SPEC §5.8 + §6's task table). Owned by this
 * configurator:
 *
 * <ul>
 *   <li>The {@code maven} publication ({@code groupId} = {@link AllayProperties#groupId},
 *       {@code artifactId} = {@code modId}, {@code version} =
 *       {@code {modVersion}+{minecraftVersion}}). Registered only when both
 *       Maven credentials are present (gating already enforced in
 *       {@link CorePluginsConfigurator}, which only applies
 *       {@code maven-publish} in that case).</li>
 *   <li>The {@code RoundaroundMaven} remote repository with
 *       {@link PasswordCredentials} pulled from the same gradle.properties keys.</li>
 *   <li>{@code afterEvaluate} primary-artifact wiring: {@code java}
 *       software component for non-bundling consumers and library-mode
 *       projects, the {@code shadowJar} task for consumers that bundle a
 *       library (per SPEC §5.8).</li>
 *   <li>Per-variant additional artifacts (binary + sources from
 *       {@link VariantJarsTask}) attached to the publication with
 *       classifiers {@code {variant}} / {@code {variant}-sources} (SPEC
 *       §5.8 + §5.10).</li>
 *   <li>{@code publishLocal} and {@code publishRelease} convenience
 *       aliases for the standard maven-publish task names that the
 *       publication generates (SPEC §6).</li>
 *   <li>{@link OpenLocalMavenRepoTask} ({@code openMavenLocalRepo}).</li>
 * </ul>
 *
 * <p>This configurator also wires the variant JARs into Gradle's
 * {@code GenerateModuleMetadata} task so the generated module-metadata
 * file picks up the variant artifacts (closes the only Phase 10 line
 * item that was previously deferred).
 */
public final class PublishingConfigurator implements Configurator {

    /** Publication name. Drives the generated task names ({@code publishMavenPublicationTo…}). */
    public static final String PUBLICATION_NAME = "maven";

    private final AllayProperties properties;

    public PublishingConfigurator(AllayProperties properties) {
        this.properties = properties;
    }

    @Override
    public void apply(Project project) {
        // openMavenLocalRepo is always available — it's a developer convenience
        // task that doesn't depend on creds or any publication state.
        TaskProvider<OpenLocalMavenRepoTask> openLocal = project.getTasks().register(
                "openMavenLocalRepo", OpenLocalMavenRepoTask.class, task -> {
                    task.getMavenLocalUrl().set(project.provider(() ->
                            project.getRepositories().mavenLocal().getUrl().toString()));
                    task.getGroupId().set(properties.groupId);
                    task.getModId().set(properties.modId);
                    task.getFullVersion().set(properties.fullVersion());
                });

        // The remaining wiring needs maven-publish to be applied. CorePluginsConfigurator
        // only applies it when creds are present; bail out otherwise — there's no
        // publication to register and no remote repo to point at.
        if (!properties.hasMavenCredentials()) {
            return;
        }

        PublishingExtension publishing =
                project.getExtensions().getByType(PublishingExtension.class);

        publishing.getPublications().register(
                PUBLICATION_NAME, MavenPublication.class, publication -> {
                    publication.setGroupId(properties.groupId.get());
                    publication.setArtifactId(properties.modId.get());
                    publication.setVersion(properties.fullVersion().get());
                });

        publishing.getRepositories().maven(repo -> {
            repo.setName(Constants.Repositories.ROUNDAROUND_NAME);
            repo.setUrl(Constants.Repositories.ROUNDAROUND_URL);
            repo.credentials(PasswordCredentials.class, creds -> {
                creds.setUsername(properties.selfHostedMavenUser.get());
                creds.setPassword(properties.selfHostedMavenPass.get());
            });
        });

        // publishLocal / publishRelease aliases. The maven-publish plugin generates
        // the underlying task names from the publication name and repo name —
        // expose simple aliases so consumer build commands stay readable
        // (./gradlew publishLocal vs ./gradlew publishMavenPublicationToMavenLocal).
        registerPublishAliases(project);

        // Primary-artifact wiring + per-variant attachments + GenerateModuleMetadata
        // wiring. All three depend on DSL state (library opt-in, variants list)
        // that's only finalized in afterEvaluate.
        project.afterEvaluate(p -> wireArtifacts(p, publishing));
    }

    private static void registerPublishAliases(Project project) {
        // The generated task names follow the maven-publish convention:
        //   publish{PublicationName}PublicationTo{RepoName}Repository
        // Using project.tasks.named to pick them up lazily so we don't realize
        // them at config time.
        String localTaskName = "publish" + capitalize(PUBLICATION_NAME)
                + "PublicationToMavenLocal";
        String remoteTaskName = "publish" + capitalize(PUBLICATION_NAME)
                + "PublicationTo" + Constants.Repositories.ROUNDAROUND_NAME + "Repository";

        project.getTasks().register("publishLocal", task -> {
            task.setGroup("Allay");
            task.setDescription("Convenience alias for " + localTaskName + ".");
            task.dependsOn(localTaskName);
        });
        project.getTasks().register("publishRelease", task -> {
            task.setGroup("Allay");
            task.setDescription("Convenience alias for " + remoteTaskName + ".");
            task.dependsOn(remoteTaskName);
        });
    }

    private void wireArtifacts(Project project, PublishingExtension publishing) {
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);
        LibraryExtension library = extension.getLibrary();
        VariantsExtension variants = extension.getVariants();

        boolean useShadow = !extension.isConfiguredForLibrary()
                && library.isActive(properties.libraryId.getOrNull());

        publishing.getPublications().named(PUBLICATION_NAME, MavenPublication.class, publication -> {
            if (useShadow) {
                // Bundling consumer: the shaded jar IS the primary artifact. We add
                // it explicitly rather than going through publication.from(java),
                // because the standard `jar` is disabled in this mode (see
                // LibraryBundleConfigurator) and pulling the java component would
                // try to consume it.
                TaskProvider<ShadowJar> shadowJarTask =
                        project.getTasks().named("shadowJar", ShadowJar.class);
                publication.artifact(shadowJarTask.get());
            } else {
                // Library mode or non-bundling consumer: standard java component
                // (carries the jar + sources jar + a POM with runtime deps).
                publication.from(project.getComponents().getByName("java"));
            }

            // Per-variant attachments (SPEC §5.10 / §5.8). variantJars produces
            // {base}-{variant}.jar and {base}-{variant}-sources.jar under
            // {buildDir}/variants/. The classifier on the published artifact is
            // the variant name for binaries, {variant}-sources for sources.
            if (variants.hasUserVariants()) {
                attachVariantArtifacts(project, publication, variants);
            }
        });
    }

    private static void attachVariantArtifacts(
            Project project, MavenPublication publication, VariantsExtension variants) {
        TaskProvider<Jar> jarTask = project.getTasks().named("jar", Jar.class);
        TaskProvider<Jar> sourcesJarTask = project.getTasks().named("sourcesJar", Jar.class);
        TaskProvider<VariantJarsTask> variantJarsTask =
                project.getTasks().named("variantJars", VariantJarsTask.class);

        // Compute the base file names from the jar/sourcesJar task outputs. These
        // are the same names VariantJarsTask uses internally (it strips ".jar" and
        // "-sources.jar" off the input filenames), so the file paths line up.
        File baseJar = jarTask.get().getArchiveFile().get().getAsFile();
        File baseSourcesJar = sourcesJarTask.get().getArchiveFile().get().getAsFile();
        String binaryBase = stripSuffix(baseJar.getName(), ".jar");
        String sourcesBase = stripSuffix(baseSourcesJar.getName(), "-sources.jar");
        File outputDir = variantJarsTask.get().getOutputDirectory().get().getAsFile();

        for (String variant : variants.getNames()) {
            File binary = new File(outputDir, binaryBase + "-" + variant + ".jar");
            File sources = new File(outputDir, sourcesBase + "-" + variant + "-sources.jar");
            publication.artifact(binary, art -> {
                art.setClassifier(variant);
                art.builtBy(variantJarsTask);
            });
            publication.artifact(sources, art -> {
                art.setClassifier(variant + "-sources");
                art.builtBy(variantJarsTask);
            });
        }

        // GenerateModuleMetadata is the Gradle task that writes the .module file
        // recording every published artifact's coordinates. Without this dep,
        // the module file can be generated before variantJars finishes and miss
        // the variant artifacts entirely. Closes the only Phase 10 line item
        // that was previously deferred.
        GenerateModuleMetadataAdapter.dependsOnVariantJars(project, variantJarsTask);
    }

    private static String stripSuffix(String s, String suffix) {
        return s.endsWith(suffix) ? s.substring(0, s.length() - suffix.length()) : s;
    }

    private static String capitalize(String s) {
        return s.substring(0, 1).toUpperCase() + s.substring(1);
    }
}
