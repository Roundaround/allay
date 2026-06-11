package me.roundaround.allay.config;

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayTaskGroups;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.publishing.OpenLocalMavenRepoTask;
import org.gradle.api.Project;
import org.gradle.api.artifacts.repositories.PasswordCredentials;
import org.gradle.api.plugins.BasePluginExtension;
import org.gradle.api.provider.Provider;
import org.gradle.api.publish.PublishingExtension;
import org.gradle.api.publish.maven.MavenPublication;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.Jar;

/**
 * Maven publishing wiring. Owned by this
 * configurator:
 *
 * <ul>
 *   <li>The {@code maven} publication ({@code groupId} = {@link AllayProperties#groupId},
 *       {@code artifactId} = {@code modId}, {@code version} =
 *       {@code {modVersion}+{minecraftVersion}}). Registered only when both
 *       Maven credentials are present (gating already enforced in
 *       {@link CorePluginsConfigurator}, which only applies
 *       {@code maven-publish} in that case).</li>
 *   <li>An optional self-hosted remote Maven repository, configured via the
 *       {@code selfHostedMavenName} / {@code selfHostedMavenUrl} properties
 *       Registered only when {@code selfHostedMavenUrl} is set —
 *       the plugin does not ship with a single-tenant default URL. Carries
 *       {@link PasswordCredentials} pulled from the
 *       {@code selfHostedMavenUser} / {@code selfHostedMavenPass} properties.</li>
 *   <li>{@code afterEvaluate} primary-artifact wiring: {@code java}
 *       software component for non-bundling consumers and library-mode
 *       projects, the {@code shadowJar} task for consumers that bundle a
 *       library.</li>
 *   <li>{@code publishLocal} (always when creds present) and
 *       {@code publishRelease} (only when the self-hosted Maven is also
 *       configured) convenience aliases for the standard maven-publish task
 *       names that the publication generates.</li>
 *   <li>{@link OpenLocalMavenRepoTask} ({@code openMavenLocalRepo}).</li>
 * </ul>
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
        Provider<String> archivesName = project.getExtensions()
                .getByType(BasePluginExtension.class)
                .getArchivesName();

        // openMavenLocalRepo is always available — it's a developer convenience
        // task that doesn't depend on creds or any publication state.
        TaskProvider<OpenLocalMavenRepoTask> openLocal = project.getTasks().register(
                "openMavenLocalRepo", OpenLocalMavenRepoTask.class, task -> {
                    task.getMavenLocalUrl().set(project.provider(() ->
                            project.getRepositories().mavenLocal().getUrl().toString()));
                    task.getGroupId().set(properties.groupId);
                    task.getModId().set(archivesName);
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

        // Register the publication skeleton without setting coordinates.
        // Gradle's maven-publish plugin eagerly realizes registered
        // publications (the register action fires during plugin apply,
        // before the build script's allay { } block runs). Calling
        // archivesName.get() here would snapshot the pre-DSL value —
        // e.g. trove-fabric-core-fabric instead of trove-fabric-core
        // when the build script suppresses the suffix via
        // archivesSuffix.set(""). Coordinates are set in wireArtifacts()
        // (afterEvaluate) where DSL state is finalized.
        publishing.getPublications().register(
                PUBLICATION_NAME, MavenPublication.class);

        if (properties.hasSelfHostedMaven()) {
            String repoName = properties.selfHostedMavenName.get();
            String repoUrl = properties.selfHostedMavenUrl.get();
            publishing.getRepositories().maven(repo -> {
                repo.setName(repoName);
                repo.setUrl(repoUrl);
                repo.credentials(PasswordCredentials.class, creds -> {
                    creds.setUsername(properties.selfHostedMavenUser.get());
                    creds.setPassword(properties.selfHostedMavenPass.get());
                });
            });
        }

        // publishLocal / publishRelease aliases. The maven-publish plugin generates
        // the underlying task names from the publication name and repo name —
        // expose simple aliases so consumer build commands stay readable
        // (./gradlew publishLocal vs ./gradlew publishMavenPublicationToMavenLocal).
        // publishRelease is gated on the self-hosted Maven being configured.
        registerPublishAliases(project);

        // Primary-artifact wiring depends on DSL state (library opt-in) that's
        // only finalized in afterEvaluate.
        project.afterEvaluate(p -> wireArtifacts(p, publishing));
    }

    private void registerPublishAliases(Project project) {
        // The generated task names follow the maven-publish convention:
        //   publish{PublicationName}PublicationTo{RepoName}Repository
        // Using project.tasks.named to pick them up lazily so we don't realize
        // them at config time.
        String localTaskName = "publish" + capitalize(PUBLICATION_NAME)
                + "PublicationToMavenLocal";

        project.getTasks().register("publishLocal", task -> {
            task.setGroup(AllayTaskGroups.PUBLISHING);
            task.setDescription("Convenience alias for " + localTaskName + ".");
            task.dependsOn(localTaskName);
        });

        if (properties.hasSelfHostedMaven()) {
            String remoteTaskName = "publish" + capitalize(PUBLICATION_NAME)
                    + "PublicationTo" + properties.selfHostedMavenName.get() + "Repository";
            project.getTasks().register("publishRelease", task -> {
                task.setGroup(AllayTaskGroups.PUBLISHING);
                task.setDescription("Convenience alias for " + remoteTaskName + ".");
                task.dependsOn(remoteTaskName);
            });
        }
    }

    private void wireArtifacts(Project project, PublishingExtension publishing) {
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);
        Provider<String> archivesName = project.getExtensions()
                .getByType(BasePluginExtension.class)
                .getArchivesName();

        boolean useShadow = !extension.isLibraryMode()
                && LibraryBundleConfigurator.hasLibraryDeps(project);
        boolean publishSources = Boolean.TRUE.equals(
                extension.getRelease().getSourcesJar().getOrElse(false));

        publishing.getPublications().named(PUBLICATION_NAME, MavenPublication.class, publication -> {
            publication.setGroupId(properties.groupId.get());
            publication.setArtifactId(archivesName.get());
            publication.setVersion(properties.fullVersion().get());

            if (useShadow) {
                // Bundling consumer: the shaded jar IS the primary artifact. We add
                // it explicitly rather than going through publication.from(java),
                // because the standard `jar` is disabled in this mode (see
                // LibraryBundleConfigurator) and pulling the java component would
                // try to consume it.
                TaskProvider<ShadowJar> shadowJarTask =
                        project.getTasks().named("shadowJar", ShadowJar.class);
                publication.artifact(shadowJarTask.get());
                // The java component (which carries the sources jar from
                // withSourcesJar()) is bypassed here, so attach sources explicitly
                // when the consumer opted in via release.sourcesJar.
                if (publishSources) {
                    publication.artifact(project.getTasks().named("sourcesJar", Jar.class).get());
                }
            } else {
                // Library mode or non-bundling consumer: standard java component
                // (carries the jar + sources jar + a POM with runtime deps).
                publication.from(project.getComponents().getByName("java"));
            }
        });
    }

    private static String capitalize(String s) {
        return s.substring(0, 1).toUpperCase() + s.substring(1);
    }
}
