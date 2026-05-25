package me.roundaround.allay.runs;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Emits an IntelliJ {@code Application} run configuration into
 * {@code {rootProjectDir}/.idea/runConfigurations/{sanitized}.xml}
 * (SPEC §5.16).
 *
 * <p>The XML carries an {@value IdeRunConfigWriter#MARKER} comment so a
 * second {@code generateRunConfigs} run regenerates it; remove that
 * comment by hand to take ownership and Allay will leave the file
 * alone afterwards.
 *
 * <p>Classpath is intentionally not enumerated — the {@code <module>}
 * reference plus IntelliJ's Gradle integration provides it. The
 * {@code <shortenClasspath name="ARGS_FILE" />} hint mirrors Loom and
 * keeps long classpaths from bumping into Windows command-line limits.
 */
public final class IntelliJRunConfigWriter implements IdeRunConfigWriter {

    @Override
    public boolean isApplicable(File rootProjectDir, File projectDir) {
        return new File(rootProjectDir, ".idea").isDirectory();
    }

    @Override
    public Path outputFor(File rootProjectDir, File projectDir, RunConfigSpec spec) {
        if (!isApplicable(rootProjectDir, projectDir)) {
            return null;
        }
        String filename = IdeRunConfigWriter.sanitizeFileName(spec.displayName()) + ".xml";
        return rootProjectDir.toPath().resolve(".idea/runConfigurations").resolve(filename);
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

    static boolean carriesMarker(Path file) throws IOException {
        return IdeRunConfigWriter.readFileSafe(file).contains(IdeRunConfigWriter.MARKER);
    }

    static String render(RunConfigSpec spec, ResolvedTokens tokens) {
        if (spec.launchStyle() == RunConfigSpec.LaunchStyle.GRADLE_TASK) {
            return renderGradleTask(spec);
        }
        StringBuilder xml = new StringBuilder();
        xml.append("<component name=\"ProjectRunConfigurationManager\">\n");
        xml.append("  <!-- ").append(IdeRunConfigWriter.MARKER).append(" -->\n");
        xml.append("  <configuration default=\"false\" name=\"")
                .append(escapeXml(spec.displayName()))
                .append("\" type=\"Application\" factoryName=\"Application\">\n");
        xml.append("    <option name=\"MAIN_CLASS_NAME\" value=\"")
                .append(escapeXml(spec.mainClass())).append("\" />\n");
        xml.append("    <module name=\"").append(escapeXml(spec.ideaModuleName())).append("\" />\n");

        String programArgs = joinArgs(tokens.programArgs());
        xml.append("    <option name=\"PROGRAM_PARAMETERS\" value=\"")
                .append(escapeXml(programArgs)).append("\" />\n");

        String vmArgs = renderVmArgs(spec, tokens);
        xml.append("    <option name=\"VM_PARAMETERS\" value=\"")
                .append(escapeXml(vmArgs)).append("\" />\n");

        xml.append("    <option name=\"WORKING_DIRECTORY\" value=\"")
                .append(escapeXml("$PROJECT_DIR$/" + relativeWorkDir(spec))).append("\" />\n");

        xml.append("    <method v=\"2\">\n");
        xml.append("      <option name=\"Make\" enabled=\"true\" />\n");
        xml.append("    </method>\n");

        xml.append("    <envs>\n");
        for (Map.Entry<String, String> e : tokens.envVars().entrySet()) {
            xml.append("      <env name=\"").append(escapeXml(e.getKey()))
                    .append("\" value=\"").append(escapeXml(e.getValue())).append("\" />\n");
        }
        xml.append("    </envs>\n");

        xml.append("    <shortenClasspath name=\"ARGS_FILE\" />\n");
        xml.append("  </configuration>\n");
        xml.append("</component>\n");
        return xml.toString();
    }

    /**
     * Emit IntelliJ's {@code GradleRunConfiguration} XML — invokes
     * {@code ./gradlew :{taskName}} from the root project. Used by
     * the authenticated client launch so token refresh runs at task
     * time rather than baked-in-at-config-time (SPEC §5.12).
     */
    static String renderGradleTask(RunConfigSpec spec) {
        StringBuilder xml = new StringBuilder();
        xml.append("<component name=\"ProjectRunConfigurationManager\">\n");
        xml.append("  <!-- ").append(IdeRunConfigWriter.MARKER).append(" -->\n");
        xml.append("  <configuration default=\"false\" name=\"")
                .append(escapeXml(spec.displayName()))
                .append("\" type=\"GradleRunConfiguration\" factoryName=\"Gradle\">\n");
        xml.append("    <ExternalSystemSettings>\n");
        xml.append("      <option name=\"executionName\" />\n");
        xml.append("      <option name=\"externalProjectPath\" value=\"$PROJECT_DIR$\" />\n");
        xml.append("      <option name=\"externalSystemIdString\" value=\"GRADLE\" />\n");
        xml.append("      <option name=\"scriptParameters\" value=\"\" />\n");
        xml.append("      <option name=\"taskDescriptions\"><list /></option>\n");
        xml.append("      <option name=\"taskNames\">\n");
        xml.append("        <list>\n");
        // qualifiedTaskPath() prefixes the subproject path when applicable
        // (":fabric:runClientNoMod") so the IDE-driven invocation resolves
        // in multi-subproject layouts. For single-project consumers it
        // emits the existing ":taskName" shape.
        xml.append("          <option value=\"").append(escapeXml(spec.qualifiedTaskPath())).append("\" />\n");
        xml.append("        </list>\n");
        xml.append("      </option>\n");
        xml.append("      <option name=\"vmOptions\" value=\"\" />\n");
        xml.append("    </ExternalSystemSettings>\n");
        xml.append("    <ExternalSystemDebugServerProcess>true</ExternalSystemDebugServerProcess>\n");
        xml.append("    <ExternalSystemReattachDebugProcess>true</ExternalSystemReattachDebugProcess>\n");
        xml.append("    <DebugAllEnabled>false</DebugAllEnabled>\n");
        xml.append("    <method v=\"2\" />\n");
        xml.append("  </configuration>\n");
        xml.append("</component>\n");
        return xml.toString();
    }

    private static String renderVmArgs(RunConfigSpec spec, ResolvedTokens tokens) {
        List<String> all = new java.util.ArrayList<>();
        all.addAll(spec.jvmArgs());
        all.addAll(tokens.jvmArgs());
        for (Map.Entry<String, String> e : spec.systemProperties().entrySet()) {
            all.add("-D" + e.getKey() + "=" + e.getValue());
        }
        return joinArgs(all);
    }

    static String relativeWorkDir(RunConfigSpec spec) {
        // The spec records the absolute working dir; for the IntelliJ
        // template we want it relative to $PROJECT_DIR$, which IDEA
        // resolves to the directory containing the .idea/ folder. In our
        // layout that's the root project, and `run` is the convention.
        return spec.workingDir().getName();
    }

    static String joinArgs(List<String> args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) sb.append(' ');
            String arg = args.get(i);
            if (arg.contains(" ") && !arg.startsWith("\"")) {
                sb.append('"').append(arg).append('"');
            } else {
                sb.append(arg);
            }
        }
        return sb.toString();
    }

    static String escapeXml(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
