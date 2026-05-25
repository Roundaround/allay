package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.gamepatch.PatchGameJarForInjectionTask;
import me.roundaround.allay.sources.GenPatchedGameSourcesTask;
import org.gradle.api.Project;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.compile.JavaCompile;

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
 * as a normal GAV coordinate with {@code exclusiveContent} scoping.
 *
 * <p>Must run AFTER both {@link PatchGameJarConfigurator} (registers
 * {@code patchGameJarForInjection}) and the patched-sources task
 * registration in {@link SourcesConfigurator} (registers
 * {@code genPatchedGameSources}).
 */
public final class GameSourceAttachConfigurator implements Configurator {

    private static final String REPO_GROUP = "allay.minecraft";
    private static final String REPO_ARTIFACT = "patched-client";

    private final AllayProperties properties;

    public GameSourceAttachConfigurator(AllayProperties properties) {
        this.properties = properties;
    }

    @Override
    public void apply(Project project) {
        String version = properties.minecraftVersion.get();
        File repoRoot = new File(project.getProjectDir(), ".gradle/allay/game/repo");
        Path artifactDir = repoRoot.toPath()
                .resolve(REPO_GROUP.replace('.', '/'))
                .resolve(REPO_ARTIFACT)
                .resolve(version);

        File bytecodeJar = artifactDir.resolve(REPO_ARTIFACT + "-" + version + ".jar").toFile();
        File sourcesJar = artifactDir.resolve(REPO_ARTIFACT + "-" + version + "-sources.jar").toFile();
        File pomFile = artifactDir.resolve(REPO_ARTIFACT + "-" + version + ".pom").toFile();

        // Wire the patched bytecode task output into the repo layout.
        TaskProvider<PatchGameJarForInjectionTask> patchTask = project.getTasks()
                .named("patchGameJarForInjection", PatchGameJarForInjectionTask.class);
        patchTask.configure(task -> task.getPatchedJar().fileValue(bytecodeJar));

        // Wire the patched sources task output into the repo layout.
        TaskProvider<GenPatchedGameSourcesTask> sourcesTask = project.getTasks()
                .named("genPatchedGameSources", GenPatchedGameSourcesTask.class);
        sourcesTask.configure(task -> task.getPatchedSourcesJar().fileValue(sourcesJar));

        // Write the POM eagerly — it's a static file that only contains
        // the GAV with no dependencies. Writing at config time means
        // IntelliJ can resolve the dependency during sync even before the
        // tasks have run (the JARs won't exist yet, but the POM lets
        // Gradle construct the dependency graph).
        writePom(pomFile, version);

        // Register the local repo with exclusiveContent so it only serves
        // this synthetic coordinate and doesn't shadow anything else.
        project.getRepositories().exclusiveContent(spec -> {
            spec.forRepository(() -> project.getRepositories().maven(repo -> {
                repo.setName("AllayGameArtifacts");
                repo.setUrl(repoRoot);
                repo.metadataSources(sources -> {
                    sources.mavenPom();
                    sources.artifact();
                });
            }));
            spec.filter(filter -> filter.includeModule(REPO_GROUP, REPO_ARTIFACT));
        });

        // Declare on `implementation` (not `compileOnly`) so IntelliJ
        // maps it to COMPILE scope — `compileOnly` maps to PROVIDED
        // which some IntelliJ+Gradle combinations don't resolve into
        // the editor classpath. The runtime duplicate is harmless: the
        // loader's own install pipeline loads MC classes at runtime via
        // its class-layer mechanism, so this JAR on runtimeClasspath is
        // ignored.
        project.afterEvaluate(p ->
                p.getDependencies().add("implementation", REPO_GROUP + ":" + REPO_ARTIFACT + ":" + version));

        // The bytecode JAR must exist before compileClasspath resolves.
        // Wire an explicit dependsOn so Gradle runs the patching task
        // before any task that resolves compileClasspath.
        project.getTasks().withType(JavaCompile.class).configureEach(task ->
                task.dependsOn(patchTask));
    }

    private static void writePom(File pomFile, String version) {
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
                """.formatted(REPO_GROUP, REPO_ARTIFACT, version);
        try {
            Files.createDirectories(pomFile.toPath().getParent());
            Files.writeString(pomFile.toPath(), pom, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write game artifact POM", e);
        }
    }
}
