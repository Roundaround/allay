package me.roundaround.allay.runs;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Emits an Eclipse JDT {@code .launch} file into
 * {@code {projectDir}/.eclipse/launches/{sanitized}.launch}
 * (SPEC §5.16). Buildship-classpath-aware — Eclipse sources runtime
 * deps from the Buildship project model rather than from an enumerated
 * list inside the launch file.
 *
 * <p>Detection: the writer activates when {@code {projectDir}/.project}
 * exists (that's the file Eclipse / Buildship lays down to mark a
 * project root, regardless of whether the user is using vanilla
 * Eclipse or one of the Eclipse-based IDEs that share the format).
 *
 * <p>Marker behavior matches {@link IntelliJRunConfigWriter}: an XML
 * comment with {@value IdeRunConfigWriter#MARKER} is written as the
 * first child of the launchConfiguration. Re-runs only overwrite when
 * the marker is still present.
 */
public final class EclipseRunConfigWriter implements IdeRunConfigWriter {

    @Override
    public boolean isApplicable(File rootProjectDir, File projectDir) {
        return new File(projectDir, ".project").isFile();
    }

    @Override
    public Path outputFor(File rootProjectDir, File projectDir, RunConfigSpec spec) {
        if (!isApplicable(rootProjectDir, projectDir)) {
            return null;
        }
        String filename = IdeRunConfigWriter.sanitizeFileName(spec.displayName()) + ".launch";
        return projectDir.toPath().resolve(".eclipse/launches").resolve(filename);
    }

    @Override
    public void write(
            File rootProjectDir,
            File projectDir,
            RunConfigSpec spec,
            ResolvedTokens tokens) throws IOException {
        Path target = outputFor(rootProjectDir, projectDir, spec);
        if (target == null) {
            return;
        }
        if (Files.exists(target) && !carriesMarker(target)) {
            return;
        }
        IdeRunConfigWriter.writeFile(target, render(spec, tokens));
    }

    private static boolean carriesMarker(Path file) throws IOException {
        return IdeRunConfigWriter.readFileSafe(file).contains(IdeRunConfigWriter.MARKER);
    }

    static String render(RunConfigSpec spec, ResolvedTokens tokens) {
        if (spec.launchStyle() == RunConfigSpec.LaunchStyle.GRADLE_TASK) {
            return renderGradleTask(spec);
        }
        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?>\n");
        xml.append("<launchConfiguration type=\"org.eclipse.jdt.launching.localJavaApplication\">\n");
        xml.append("    <!-- ").append(IdeRunConfigWriter.MARKER).append(" -->\n");

        String project = spec.projectName();
        xml.append("    <listAttribute key=\"org.eclipse.debug.core.MAPPED_RESOURCE_PATHS\">\n");
        xml.append("        <listEntry value=\"/").append(IntelliJRunConfigWriter.escapeXml(project)).append("\"/>\n");
        xml.append("    </listAttribute>\n");
        xml.append("    <listAttribute key=\"org.eclipse.debug.core.MAPPED_RESOURCE_TYPES\">\n");
        xml.append("        <listEntry value=\"4\"/>\n");
        xml.append("    </listAttribute>\n");

        xml.append("    <mapAttribute key=\"org.eclipse.debug.core.environmentVariables\">\n");
        for (Map.Entry<String, String> e : tokens.envVars().entrySet()) {
            xml.append("        <mapEntry key=\"").append(IntelliJRunConfigWriter.escapeXml(e.getKey()))
                    .append("\" value=\"").append(IntelliJRunConfigWriter.escapeXml(e.getValue())).append("\"/>\n");
        }
        xml.append("    </mapAttribute>\n");

        if (spec.kind() == RunConfigSpec.Kind.CLIENT) {
            // LWJGL 3 requires this on macOS; harmless elsewhere.
            xml.append("    <booleanAttribute key=\"org.eclipse.jdt.launching.ATTR_USE_START_ON_FIRST_THREAD\" value=\"true\"/>\n");
        }
        xml.append("    <stringAttribute key=\"org.eclipse.jdt.launching.CLASSPATH_PROVIDER\" value=\"org.eclipse.buildship.core.classpathprovider\"/>\n");
        xml.append("    <stringAttribute key=\"org.eclipse.jdt.launching.MAIN_TYPE\" value=\"")
                .append(IntelliJRunConfigWriter.escapeXml(spec.mainClass())).append("\"/>\n");

        String programArgs = IntelliJRunConfigWriter.joinArgs(tokens.programArgs());
        xml.append("    <stringAttribute key=\"org.eclipse.jdt.launching.PROGRAM_ARGUMENTS\" value=\"")
                .append(IntelliJRunConfigWriter.escapeXml(programArgs)).append("\"/>\n");

        xml.append("    <stringAttribute key=\"org.eclipse.jdt.launching.PROJECT_ATTR\" value=\"")
                .append(IntelliJRunConfigWriter.escapeXml(project)).append("\"/>\n");

        String vmArgs = renderVmArgs(spec, tokens);
        xml.append("    <stringAttribute key=\"org.eclipse.jdt.launching.VM_ARGUMENTS\" value=\"")
                .append(IntelliJRunConfigWriter.escapeXml(vmArgs)).append("\"/>\n");

        xml.append("    <stringAttribute key=\"org.eclipse.jdt.launching.WORKING_DIRECTORY\" value=\"")
                .append(IntelliJRunConfigWriter.escapeXml(
                        "${workspace_loc:" + project + "}/" + spec.workingDir().getName())).append("\"/>\n");

        // Buildship-style argfile shortening (matches Loom).
        xml.append("    <booleanAttribute key=\"org.eclipse.jdt.launching.ATTR_ATTR_USE_ARGFILE\" value=\"true\"/>\n");

        xml.append("</launchConfiguration>\n");
        return xml.toString();
    }

    /**
     * Emit an Eclipse Buildship launch config that invokes
     * {@code ./gradlew :{taskName}} from the project. Used by the
     * authenticated client launch (SPEC §5.12) so token refresh
     * happens at Gradle-task time rather than at IDE-launch time.
     */
    static String renderGradleTask(RunConfigSpec spec) {
        String project = spec.projectName();
        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?>\n");
        xml.append("<launchConfiguration type=\"org.eclipse.buildship.core.launch.runconfiguration\">\n");
        xml.append("    <!-- ").append(IdeRunConfigWriter.MARKER).append(" -->\n");
        // qualifiedTaskPath() prefixes the subproject path when applicable
        // (":fabric:runClientNoMod") so the IDE-driven invocation resolves
        // in multi-subproject layouts. For single-project consumers it
        // emits the existing ":taskName" shape.
        xml.append("    <stringAttribute key=\"tasks\" value=\"")
                .append(IntelliJRunConfigWriter.escapeXml(spec.qualifiedTaskPath())).append("\"/>\n");
        xml.append("    <stringAttribute key=\"working_dir\" value=\"${workspace_loc:")
                .append(IntelliJRunConfigWriter.escapeXml(project)).append("}\"/>\n");
        xml.append("    <booleanAttribute key=\"build_scans_enabled\" value=\"false\"/>\n");
        xml.append("    <booleanAttribute key=\"offline_mode\" value=\"false\"/>\n");
        xml.append("    <booleanAttribute key=\"show_console_view\" value=\"true\"/>\n");
        xml.append("    <booleanAttribute key=\"show_execution_view\" value=\"true\"/>\n");
        xml.append("</launchConfiguration>\n");
        return xml.toString();
    }

    private static String renderVmArgs(RunConfigSpec spec, ResolvedTokens tokens) {
        List<String> all = new java.util.ArrayList<>();
        all.addAll(spec.jvmArgs());
        all.addAll(tokens.jvmArgs());
        for (Map.Entry<String, String> e : spec.systemProperties().entrySet()) {
            all.add("-D" + e.getKey() + "=" + e.getValue());
        }
        return IntelliJRunConfigWriter.joinArgs(all);
    }
}
