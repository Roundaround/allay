package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.gamepatch.PatchGameJarForInjectionTask;
import me.roundaround.allay.runs.LoaderProfile;
import me.roundaround.allay.sources.GenPatchedGameSourcesTask;
import org.gradle.api.Project;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.plugins.ide.idea.model.IdeaModel;
import org.gradle.api.tasks.compile.JavaCompile;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Wires the patched game bytecode JAR and patched game sources JAR
 * into a local Maven repository layout so that IntelliJ's Gradle
 * importer auto-discovers the sources during project sync. Without
 * this, file-based dependencies ({@code project.files(...)}) have no
 * source attachment and "Go to Definition" shows decompiled bytecode.
 *
 * <p>The local repo lives at
 * {@code {projectDir}/.gradle/allay/game/repo/} with a standard
 * Maven layout. The dependency is declared on {@code compileOnly}
 * as a normal GAV coordinate with a content filter.
 *
 * <p>In multi-loader builds, each per-loader subproject publishes to
 * a loader-qualified artifact ID ({@code patched-client-fabric},
 * {@code patched-client-neoforge}, {@code patched-client-forge}) so
 * IntelliJ treats them as distinct libraries and attaches the correct
 * per-loader sources to each module. Without the qualifier, IntelliJ
 * deduplicates by GAV and picks one resolution for all modules.
 *
 * <p>Must run AFTER both {@link PatchGameJarConfigurator} (registers
 * {@code patchGameJarForInjection}) and the patched-sources task
 * registration in {@link SourcesConfigurator} (registers
 * {@code genPatchedGameSources}).
 */
public final class GameSourceAttachConfigurator implements Configurator {

    private static final String REPO_GROUP = "allay.minecraft";
    private static final String REPO_ARTIFACT_BASE = "patched-client";

    private final AllayProperties properties;
    private final @Nullable LoaderProfile activeLoader;

    public GameSourceAttachConfigurator(AllayProperties properties) {
        this(properties, null);
    }

    public GameSourceAttachConfigurator(AllayProperties properties,
                                        @Nullable LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        String version = properties.minecraftVersion.get();
        String artifact = activeLoader != null
                ? REPO_ARTIFACT_BASE + "-" + activeLoader.id()
                : REPO_ARTIFACT_BASE;
        File repoRoot = new File(project.getProjectDir(), ".gradle/allay/game/repo");
        Path artifactDir = repoRoot.toPath()
                .resolve(REPO_GROUP.replace('.', '/'))
                .resolve(artifact)
                .resolve(version);

        File bytecodeJar = artifactDir.resolve(artifact + "-" + version + ".jar").toFile();
        File sourcesJar = artifactDir.resolve(artifact + "-" + version + "-sources.jar").toFile();
        File pomFile = artifactDir.resolve(artifact + "-" + version + ".pom").toFile();

        // Wire the patched bytecode task output into the repo layout.
        TaskProvider<PatchGameJarForInjectionTask> patchTask = project.getTasks()
                .named("patchGameJarForInjection", PatchGameJarForInjectionTask.class);
        patchTask.configure(task -> task.getPatchedJar().fileValue(bytecodeJar));

        // Wire the patched sources task output into the repo layout.
        // In loader-neutral library mode, SourcesConfigurator is not applied
        // so genPatchedGameSources does not exist — skip source attachment.
        if (project.getTasks().getNames().contains("genPatchedGameSources")) {
            TaskProvider<GenPatchedGameSourcesTask> sourcesTask = project.getTasks()
                    .named("genPatchedGameSources", GenPatchedGameSourcesTask.class);
            sourcesTask.configure(task -> task.getPatchedSourcesJar().fileValue(sourcesJar));
        }

        // Write the POM eagerly — it's a static file that only contains
        // the GAV with no dependencies. Writing at config time means
        // IntelliJ can resolve the dependency during sync even before the
        // tasks have run (the JARs won't exist yet, but the POM lets
        // Gradle construct the dependency graph).
        writePom(pomFile, artifact, version);

        // AL-074: configuration-cache store resolves compileClasspath before any
        // task runs, so on a cold checkout the missing jar fails the first build.
        // Seed a placeholder; patchGameJarForInjection overwrites it on first run.
        project.getProviders().of(SeedPlaceholderJar.class,
                spec -> spec.parameters(params -> params.getJarFile().fileValue(bytecodeJar))).get();

        // Register the local repo with a content filter so it only
        // serves our synthetic coordinate.
        project.getRepositories().maven(repo -> {
            repo.setName("AllayGameArtifacts");
            repo.setUrl(repoRoot);
            repo.metadataSources(sources -> {
                sources.mavenPom();
                sources.artifact();
            });
            repo.content(content -> content.includeModule(REPO_GROUP, artifact));
        });

        // Declare on `compileOnly` so the synthetic coordinate does not
        // leak into published POMs for library modules. IntelliJ still
        // resolves sources from the local repo's -sources.jar during
        // sync. Declared at apply time (not afterEvaluate) so Gradle
        // sync sees it during initial project evaluation.
        project.getDependencies().add("compileOnly",
                REPO_GROUP + ":" + artifact + ":" + version);

        // IntelliJ's Gradle importer only fetches -sources.jar for Maven
        // coordinates when the module asks for it; Loom did this too.
        project.getPluginManager().apply("idea");
        IdeaModel idea = project.getExtensions().getByType(IdeaModel.class);
        idea.getModule().setDownloadSources(true);

        // The bytecode JAR must exist before compileClasspath resolves.
        // Wire an explicit dependsOn so Gradle runs the patching task
        // before any task that resolves compileClasspath.
        project.getTasks().withType(JavaCompile.class).configureEach(task ->
                task.dependsOn(patchTask));
    }

    /**
     * Seeds the placeholder from inside a {@link ValueSource} so the
     * "is it there yet?" probe never lands in the configuration cache as
     * a file-system input.
     *
     * <p>Checking inline invalidated the entry this configurator had just
     * created: Gradle recorded the JAR as absent, the same configuration
     * pass then wrote it, and the next invocation reported the file as
     * newly created and re-ran configuration. Every consumer paid a
     * second configuration phase on a fresh checkout. A ValueSource is
     * judged by its obtained value instead, and this one returns a path
     * that never changes.
     */
    public abstract static class SeedPlaceholderJar
            implements ValueSource<String, SeedPlaceholderJar.Params> {

        public interface Params extends ValueSourceParameters {
            RegularFileProperty getJarFile();
        }

        @Override
        public String obtain() {
            File jarFile = getParameters().getJarFile().get().getAsFile();
            if (!jarFile.isFile()) {
                writePlaceholderJar(jarFile);
            }
            return jarFile.getAbsolutePath();
        }
    }

    private static void writePlaceholderJar(File jarFile) {
        java.util.jar.Manifest manifest = new java.util.jar.Manifest();
        manifest.getMainAttributes().put(java.util.jar.Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Allay-Placeholder", "true");
        try {
            Files.createDirectories(jarFile.toPath().getParent());
            try (var out = new java.util.jar.JarOutputStream(
                    Files.newOutputStream(jarFile.toPath()), manifest)) {
                out.flush();
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write placeholder game artifact JAR", e);
        }
    }

    private static void writePom(File pomFile, String artifact, String version) {
        String pom = """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd"
                         xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>%s</groupId>
                  <artifactId>%s</artifactId>
                  <version>%s</version>
                </project>
                """.formatted(REPO_GROUP, artifact, version);
        try {
            Files.createDirectories(pomFile.toPath().getParent());
            Files.writeString(pomFile.toPath(), pom, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write game artifact POM", e);
        }
    }
}
