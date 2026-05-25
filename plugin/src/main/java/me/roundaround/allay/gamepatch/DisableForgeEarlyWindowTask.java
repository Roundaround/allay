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
 *
 * <p>Forge's fmlearlydisplay splash calls GLFW before MC's main init.
 * On a Linux Wayland session, fmlearlydisplay's GLFW init picks the
 * Wayland backend; MC's later {@code GLX._initGlfw} hints
 * {@code GLFW_PLATFORM_X11} but it's too late — the platform is
 * already selected. The stale error from fmlearlydisplay's
 * {@code glfwGetWindowPos} (Wayland doesn't expose absolute window
 * coordinates) is then promoted to fatal by {@code checkGlfwError}.
 *
 * <p>Disabling fmlearlydisplay makes MC's {@code GLX._initGlfw} the
 * first GLFW init, its X11 hint wins, and runClient proceeds cleanly.
 *
 * <p>Round-trips through {@link TomlDocument}: if the file exists,
 * parses it, sets one key, and writes back (preserving every other
 * key). When absent, writes a fresh minimal file — FML's
 * {@code FMLConfig} fills in defaults for missing keys.
 */
public abstract class DisableForgeEarlyWindowTask extends DefaultTask {

    private static final String CONFIG_KEY = "earlyWindowControl";

    public DisableForgeEarlyWindowTask() {
        setGroup(me.roundaround.allay.AllayTaskGroups.SETUP);
        setDescription(
                "Write earlyWindowControl=false into <runDir>/config/fml.toml so Forge skips its "
                        + "fmlearlydisplay splash (Wayland GLFW workaround).");
    }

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
