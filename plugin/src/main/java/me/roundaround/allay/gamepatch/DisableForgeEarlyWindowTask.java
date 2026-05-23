package me.roundaround.allay.gamepatch;

import me.roundaround.allay.util.toml.TomlDocument;
import org.gradle.api.DefaultTask;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Write {@code earlyWindowControl = false} into
 * {@code <runDir>/config/fml.toml} so Forge's
 * {@code ImmediateWindowHandler.load} takes the {@code DummyProvider}
 * branch and {@code fmlearlydisplay} never opens its startup splash.
 * AL-045 — fmlearlydisplay's GLFW interaction with Wayland sessions
 * makes Forge runClient unlaunchable on the maintainer's Linux box
 * out of the box; disabling the splash via FML's own opt-out config
 * is the only known path that addresses both observed failure modes
 * (the {@code crashElegantly} dialog with "glfwInit failed", and the
 * later position-query crash report).
 *
 * <h2>Why this, not an env-var workaround</h2>
 *
 * Two other paths were prototyped and rejected:
 *
 * <ul>
 *   <li>Setting {@code WAYLAND_DISPLAY=""} in the Forge JavaExec's
 *       environment. Idea: GLFW's auto-detect falls through to X11
 *       when WAYLAND_DISPLAY is empty/unset. Tested 2026-05-22 — the
 *       {@code glfwInit failed} dialog still appeared, so GLFW's
 *       Wayland-vs-X11 selection logic looks at more than just that
 *       env var. Backed out without committing.</li>
 *   <li>Setting {@code -Dorg.lwjgl.glfw.platform=x11} as a JVM arg.
 *       LWJGL 3.4.1's {@code Configuration} class doesn't ship the
 *       {@code GLFW_PLATFORM} field (verified by reading
 *       lwjgl-3.4.1-sources.jar's {@code Configuration.java}), so
 *       there's no LWJGL-side override for this in our pin.</li>
 * </ul>
 *
 * Both attempts fight GLFW's runtime selection from outside the
 * library. Disabling fmlearlydisplay sidesteps the whole class — MC's
 * later {@code GLX._initGlfw} (which the disassembled bytecode shows
 * calling {@code glfwInitHint(GLFW_PLATFORM, GLFW_PLATFORM_X11)}
 * before its own {@code glfwInit}) becomes the first GLFW init, and
 * X11 wins on the first call.
 *
 * <h2>Why ForgeGradle doesn't need this</h2>
 *
 * Both FG_6.0 and FG_7.0 ship no Wayland handling in their run-task
 * surface, suggesting the maintainers either don't develop on
 * Wayland or accept the dialog as user-side noise. The
 * {@code earlyWindowControl} flag is FML's own documented opt-out,
 * so the route doesn't depend on private API or workarounds against
 * the loader — we're using a switch Forge already provides.
 *
 * <h2>File handling</h2>
 *
 * Round-trips through {@link TomlDocument}: if
 * {@code <runDir>/config/fml.toml} exists, parses it, sets one key,
 * and writes back (preserving every other key the user / FML may
 * have authored). When the file is absent, writes a fresh minimal
 * file with just the one entry — FML's {@code FMLConfig} fills in
 * defaults for missing keys via its {@code ConfigSpec}, so a single-
 * key file behaves identically to the standard FML config.
 *
 * <h2>Gating</h2>
 *
 * The configurator registers this task only when the active loader
 * is Forge AND {@code allay_forge_disable_early_window != false}
 * AND the current OS is Linux (Windows / macOS don't hit the
 * Wayland-GLFW interaction, so the splash works there and there's
 * no reason to skip it). Users who want the splash on Linux can
 * flip {@code allay_forge_disable_early_window=false} in
 * {@code gradle.properties} — runClient will then hit the original
 * fmlearlydisplay failures.
 */
public abstract class DisableForgeEarlyWindowTask extends DefaultTask {

    private static final String CONFIG_KEY = "earlyWindowControl";

    public DisableForgeEarlyWindowTask() {
        setGroup("Allay");
        setDescription(
                "Write earlyWindowControl=false into <runDir>/config/fml.toml so Forge skips its "
                        + "fmlearlydisplay splash. Workaround for Wayland-session GLFW failures — "
                        + "see class javadoc.");
    }

    /**
     * The {@code <runDir>/config/fml.toml} the task writes. Declared
     * {@link OutputFile} so Gradle's incremental machinery skips
     * the rewrite when the file already has the right content. The
     * configurator computes the path from the run dir and wires it
     * here; the task creates the {@code config/} subdirectory if it
     * doesn't already exist.
     */
    @OutputFile
    public abstract org.gradle.api.file.RegularFileProperty getFmlTomlFile();

    @TaskAction
    public void disable() throws IOException {
        Path fmlToml = getFmlTomlFile().get().getAsFile().toPath();
        Files.createDirectories(fmlToml.getParent());

        TomlDocument doc;
        if (Files.isRegularFile(fmlToml)) {
            String existing = Files.readString(fmlToml, StandardCharsets.UTF_8);
            doc = TomlDocument.parse(existing);
        } else {
            doc = TomlDocument.empty();
        }

        doc.set(CONFIG_KEY, false);

        Files.writeString(fmlToml, doc.render(), StandardCharsets.UTF_8);
        getLogger().lifecycle(
                "Allay: wrote {} = false to {} (Forge fmlearlydisplay disabled for this run dir)",
                CONFIG_KEY, fmlToml);
    }
}
