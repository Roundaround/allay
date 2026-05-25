package me.roundaround.allay.devworld;

import me.roundaround.allay.AllayTaskGroups;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Initializes the dev working directory ({@code {projectDir}/run/} by
 * default) by writing {@code options.txt} and {@code eula.txt} (SPEC
 * §5.11). Both files are gated by per-property toggles; {@code options.txt}
 * has a separate "overwrite if already exists" toggle so re-running the
 * task can either rewrite-in-place or leave a hand-tuned file alone.
 *
 * <p>Inputs are property-shaped so consumers can override individual
 * defaults via {@code tasks.named<PrepareDevWorldTask>("prepareDevWorld")}
 * without needing a separate DSL extension. Defaults match the values
 * SPEC §5.11 calls out.
 *
 * <p>The task's output is the working directory itself — wired as
 * {@code @OutputDirectory} so re-runs are properly cached when nothing
 * changes.
 */
public abstract class PrepareDevWorldTask extends DefaultTask {

    public PrepareDevWorldTask() {
        setGroup(AllayTaskGroups.SETUP);
        setDescription("Initialize the dev working directory (options.txt + eula.txt).");
    }

    /**
     * Working directory to initialize. Defaults to
     * {@code {projectDir}/run/} (set by {@code DevWorldConfigurator}).
     */
    @OutputDirectory
    public abstract DirectoryProperty getWorkingDirectory();

    @Input
    public abstract Property<Boolean> getInitializeOptionsTxt();

    /**
     * When {@code false} and {@code options.txt} already exists, the task
     * leaves it alone instead of rewriting in-place. Useful if a developer
     * has hand-tuned options the {@code options.txt} rewrite would
     * clobber. Default {@code true}.
     */
    @Input
    public abstract Property<Boolean> getOverwriteOptionsTxt();

    @Input
    public abstract Property<Integer> getOptionsTxtWidth();

    @Input
    public abstract Property<Integer> getOptionsTxtHeight();

    @Input
    public abstract Property<Double> getOptionsTxtSoundMaster();

    @Input
    public abstract Property<Double> getOptionsTxtSoundMusic();

    /**
     * Minecraft's narrator enum value for {@code options.txt}'s
     * {@code narrator} key: 0=Off, 1=Tells all, 2=Tells chat,
     * 3=Tells system. Default {@code 0} so an accidental F11 in
     * development doesn't trigger the voice.
     */
    @Input
    public abstract Property<Integer> getOptionsTxtNarrator();

    @Input
    public abstract Property<Boolean> getInitializeEulaTxt();

    @TaskAction
    public void prepare() throws IOException {
        Path workingDir = getWorkingDirectory().get().getAsFile().toPath();
        Files.createDirectories(workingDir);

        if (getInitializeOptionsTxt().get()) {
            writeOptionsTxt(workingDir.resolve("options.txt"));
        }

        if (getInitializeEulaTxt().get()) {
            EulaTxtWriter.write(workingDir.resolve("eula.txt"));
        }
    }

    private void writeOptionsTxt(Path target) throws IOException {
        boolean exists = Files.exists(target);
        if (exists && !getOverwriteOptionsTxt().get()) {
            // Honor the consumer's hand-tuned file. The task is still UP-TO-DATE
            // because all inputs match a previous successful run.
            getLogger().lifecycle(
                    "options.txt exists and overwriteOptionsTxt=false — leaving it alone");
            return;
        }

        OptionsTxtWriter.KnownDefaults defaults = new OptionsTxtWriter.KnownDefaults(
                getOptionsTxtWidth().get(),
                getOptionsTxtHeight().get(),
                getOptionsTxtSoundMaster().get(),
                getOptionsTxtSoundMusic().get(),
                getOptionsTxtNarrator().get());

        List<String> existing = exists ? Files.readAllLines(target) : List.of();
        List<String> rewritten = OptionsTxtWriter.rewrite(existing, defaults);
        Files.write(target, rewritten);
    }
}
