package me.roundaround.allay.runs;

import java.io.File;
import java.io.Serializable;
import java.util.List;
import java.util.Map;

/**
 * Loader-agnostic, configuration-cache-safe description of one run
 * configuration (SPEC §5.16). The same record drives both:
 *
 * <ul>
 *   <li>The canonical {@code JavaExec} task ({@code runClient},
 *       {@code runServer}, {@code runClientAuthenticated}) that
 *       {@code RunConfigConfigurator} registers, and</li>
 *   <li>The IDE run-config files emitted by {@code generateRunConfigs}
 *       (IntelliJ XML, Eclipse {@code .launch}, VS Code {@code launch.json}
 *       entry).</li>
 * </ul>
 *
 * <p>Token-bearing fields ({@link #programArgTemplates()},
 * {@link #jvmArgTemplates()}, {@link #envTemplates()}) keep the
 * {@code {asset_index}} / {@code {assets_root}} / {@code {source_roots}}
 * / {@code {natives}} / {@code {mc_version}} placeholders unresolved at
 * configuration time so the spec serializes cleanly into the configuration
 * cache. Whoever consumes the spec (the JavaExec arg providers; the
 * IDE writers' resolution pass) substitutes at task-execution time.
 *
 * <p>{@link #classpathConfigName()} names the resolvable Gradle
 * configuration that holds the run-time classpath (e.g.
 * {@code "runtimeClasspath"}). The IDE-side writers don't enumerate
 * classpath entries — IDE integrations (IntelliJ Gradle plugin, Eclipse
 * Buildship, VS Code's vscode-java + vscode-gradle) resolve the project
 * module's runtime classpath themselves at launch. The field name is
 * recorded so the JavaExec setup at config time can pick the right
 * configuration.
 *
 * <p>{@link #launchStyle()} selects the IDE-config emission shape:
 * <ul>
 *   <li>{@link LaunchStyle#APPLICATION} — direct JVM launch via the
 *       fields on this record (main class, classpath, args, JVM args,
 *       env, workdir). The IDE config is an Application/Java-launch
 *       config; the IDE attaches a debugger directly. Used for the
 *       canonical {@code runClient} / {@code runServer} that always
 *       launch with the placeholder identity.</li>
 *   <li>{@link LaunchStyle#GRADLE_TASK} — the IDE config invokes
 *       {@code ./gradlew :{taskName}} instead, delegating to the
 *       Gradle task. Used for {@code runClientAuthenticated} so the
 *       Microsoft token refresh in
 *       {@code AuthenticatedRunArgsProvider} runs at task-execution
 *       time (the IDE can't refresh tokens before a direct JVM
 *       launch). Most of the other fields on this record are unused
 *       in this mode — the Gradle task itself owns main class,
 *       classpath, args, etc.</li>
 * </ul>
 */
public record RunConfigSpec(
        String taskName,
        String displayName,
        String description,
        Kind kind,
        String mainClass,
        File workingDir,
        List<String> jvmArgs,
        List<String> jvmArgTemplates,
        Map<String, String> systemProperties,
        Map<String, String> envTemplates,
        List<String> programArgTemplates,
        String classpathConfigName,
        String ideaModuleName,
        String projectName,
        LaunchStyle launchStyle,
        String gradleProjectPath
) implements Serializable {

    public RunConfigSpec {
        jvmArgs = List.copyOf(jvmArgs);
        jvmArgTemplates = List.copyOf(jvmArgTemplates);
        systemProperties = Map.copyOf(systemProperties);
        envTemplates = Map.copyOf(envTemplates);
        programArgTemplates = List.copyOf(programArgTemplates);
        if (launchStyle == null) {
            launchStyle = LaunchStyle.APPLICATION;
        }
        if (gradleProjectPath == null || gradleProjectPath.isEmpty()) {
            gradleProjectPath = ":";
        }
    }

    /**
     * Convenience constructor preserving the 15-arg shape — defaults
     * {@link #gradleProjectPath()} to {@code ":"} (root project),
     * which is the right shape for single-project consumers and for
     * Allay's own functional tests. Multi-subproject call sites pass
     * the consumer subproject's {@code project.getPath()} so the
     * emitted IDE Gradle-task invocations resolve to the right task
     * (e.g. {@code :fabric:runClientNoMod} instead of the unresolvable
     * root-only {@code :runClientNoMod}).
     */
    public RunConfigSpec(
            String taskName,
            String displayName,
            String description,
            Kind kind,
            String mainClass,
            File workingDir,
            List<String> jvmArgs,
            List<String> jvmArgTemplates,
            Map<String, String> systemProperties,
            Map<String, String> envTemplates,
            List<String> programArgTemplates,
            String classpathConfigName,
            String ideaModuleName,
            String projectName,
            LaunchStyle launchStyle) {
        this(taskName, displayName, description, kind, mainClass, workingDir,
                jvmArgs, jvmArgTemplates, systemProperties, envTemplates,
                programArgTemplates, classpathConfigName, ideaModuleName,
                projectName, launchStyle, ":");
    }

    /**
     * Convenience constructor preserving the 14-arg shape — defaults
     * {@link #launchStyle()} to {@link LaunchStyle#APPLICATION} and
     * {@link #gradleProjectPath()} to {@code ":"}. Used by call sites
     * that pre-date the launch-style split.
     */
    public RunConfigSpec(
            String taskName,
            String displayName,
            String description,
            Kind kind,
            String mainClass,
            File workingDir,
            List<String> jvmArgs,
            List<String> jvmArgTemplates,
            Map<String, String> systemProperties,
            Map<String, String> envTemplates,
            List<String> programArgTemplates,
            String classpathConfigName,
            String ideaModuleName,
            String projectName) {
        this(taskName, displayName, description, kind, mainClass, workingDir,
                jvmArgs, jvmArgTemplates, systemProperties, envTemplates,
                programArgTemplates, classpathConfigName, ideaModuleName,
                projectName, LaunchStyle.APPLICATION, ":");
    }

    /**
     * The fully-qualified Gradle task path to invoke from this spec —
     * either {@code ":taskName"} (root project) or
     * {@code ":subprojectPath:taskName"} (subproject). Used by the
     * IDE writers when emitting {@link LaunchStyle#GRADLE_TASK} configs
     * so the IDE-driven Gradle invocation resolves to the correct
     * task in multi-subproject layouts.
     */
    public String qualifiedTaskPath() {
        if (gradleProjectPath.equals(":")) {
            return ":" + taskName;
        }
        return gradleProjectPath + ":" + taskName;
    }

    public enum Kind {CLIENT, SERVER}

    public enum LaunchStyle {APPLICATION, GRADLE_TASK}
}
