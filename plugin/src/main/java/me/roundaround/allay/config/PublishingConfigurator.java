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
import org.gradle.api.publish.maven.MavenPom;
import org.gradle.api.publish.maven.MavenPublication;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.Jar;

import java.util.List;

/**
 * Maven publishing wiring. Owned by this
 * configurator:
 *
 * <ul>
 *   <li>The {@code maven} publication ({@code groupId} = {@link AllayProperties#groupId},
 *       {@code artifactId} = {@code modId}, {@code version} =
 *       {@code {modVersion}+{minecraftVersion}}). Always registered, so a
 *       local publish never needs credentials.</li>
 *   <li>The publication's POM metadata (name, description, URL, license,
 *       developers, SCM, issue tracker) from the same {@code allay { }}
 *       fields that fill the loader manifests: {@code displayName},
 *       {@code description}, {@code homepage} (else {@code repository}),
 *       {@code license}, {@code authors}, {@code repository},
 *       {@code issues}. Unset fields are left out of the POM.</li>
 *   <li>An optional release Maven repository, configured via the
 *       {@code releaseMavenName} / {@code releaseMavenUrl} properties.
 *       Registered only when {@code releaseMavenUrl} and both Maven
 *       credentials are set — the plugin does not ship with a single-tenant
 *       default URL. Carries {@link PasswordCredentials} pulled from the
 *       {@code releaseMavenUser} / {@code releaseMavenPass} properties.</li>
 *   <li>{@code afterEvaluate} primary-artifact wiring: {@code java}
 *       software component for non-bundling consumers and library-mode
 *       projects, the {@code shadowJar} task for consumers that bundle a
 *       library.</li>
 *   <li>{@code publishLocal} (always) and {@code publishRelease} (only
 *       with the release repository) convenience aliases for the standard
 *       maven-publish task names that the publication generates.</li>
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

        if (publishesRelease()) {
            String repoName = properties.releaseMavenName.get();
            String repoUrl = properties.releaseMavenUrl.get();
            publishing.getRepositories().maven(repo -> {
                repo.setName(repoName);
                repo.setUrl(repoUrl);
                repo.credentials(PasswordCredentials.class, creds -> {
                    creds.setUsername(properties.releaseMavenUser.get());
                    creds.setPassword(properties.releaseMavenPass.get());
                });
            });
        }

        // publishLocal / publishRelease aliases. The maven-publish plugin generates
        // the underlying task names from the publication name and repo name —
        // expose simple aliases so consumer build commands stay readable
        // (./gradlew publishLocal vs ./gradlew publishMavenPublicationToMavenLocal).
        // publishRelease is gated on the release repository being registered.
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

        if (publishesRelease()) {
            String remoteTaskName = "publish" + capitalize(PUBLICATION_NAME)
                    + "PublicationTo" + properties.releaseMavenName.get() + "Repository";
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

        publishing.getPublications().named(PUBLICATION_NAME, MavenPublication.class, publication -> {
            publication.setGroupId(properties.groupId.get());
            publication.setArtifactId(archivesName.get());
            publication.setVersion(properties.fullVersion().get());
            publication.pom(pom -> applyPomMetadata(pom, extension));

            if (useShadow) {
                // Bundling consumer: the shaded jar IS the primary artifact. We add
                // it explicitly rather than going through publication.from(java),
                // because the standard `jar` is disabled in this mode (see
                // LibraryBundleConfigurator) and pulling the java component would
                // try to consume it. The java component (which carries the sources
                // jar from withSourcesJar()) is bypassed here, so attach sources
                // explicitly — a Maven publication always ships sources.
                TaskProvider<ShadowJar> shadowJarTask =
                        project.getTasks().named("shadowJar", ShadowJar.class);
                publication.artifact(shadowJarTask.get());
                publication.artifact(project.getTasks().named("sourcesJar", Jar.class).get());
            } else {
                // Library mode or non-bundling consumer: standard java component
                // (carries the jar + sources jar + a POM with runtime deps).
                publication.from(project.getComponents().getByName("java"));
            }
        });
    }

    private static void applyPomMetadata(MavenPom pom, AllayExtension extension) {
        pom.getName().set(nonBlank(extension.getDisplayName()));
        pom.getDescription().set(nonBlank(extension.getDescription()));
        pom.getUrl().set(nonBlank(extension.getHomepage()).orElse(nonBlank(extension.getRepository())));

        String license = nonBlank(extension.getLicense()).getOrNull();
        if (license != null) {
            pom.licenses(licenses -> licenses.license(l -> l.getName().set(license)));
        }
        List<String> authors = extension.getAuthors().getOrElse(List.of()).stream()
                .filter(author -> !author.isBlank())
                .toList();
        if (!authors.isEmpty()) {
            pom.developers(developers -> authors.forEach(author ->
                    developers.developer(d -> d.getName().set(author))));
        }
        String repository = nonBlank(extension.getRepository()).getOrNull();
        if (repository != null) {
            pom.scm(scm -> scm.getUrl().set(repository));
        }
        String issues = nonBlank(extension.getIssues()).getOrNull();
        if (issues != null) {
            pom.issueManagement(tracker -> tracker.getUrl().set(issues));
        }
    }

    private static Provider<String> nonBlank(Provider<String> value) {
        return value.filter(s -> !s.isBlank());
    }

    private boolean publishesRelease() {
        return properties.hasReleaseMaven() && properties.hasMavenCredentials();
    }

    private static String capitalize(String s) {
        return s.substring(0, 1).toUpperCase() + s.substring(1);
    }
}
