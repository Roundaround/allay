package me.roundaround.allay.runs;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFiles;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Emits IDE run-configuration files (IntelliJ XML, Eclipse
 * {@code .launch}, VS Code {@code launch.json} entry) for each
 * {@link RunConfigSpec} declared by {@code RunConfigConfigurator}
 * (SPEC §5.16).
 *
 * <h2>Inputs</h2>
 *
 * <ul>
 *   <li>{@link #getSpecs()} — the run-config specs themselves
 *       (CC-serializable records).</li>
 *   <li>{@link #getVersionMetadataFile()} — read at task time to resolve
 *       the {@code {asset_index}} token; declared {@code @InputFile} so
 *       a Mojang-side metadata change invalidates the IDE files.</li>
 *   <li>{@link #getAssetsDirPath()}, {@link #getNativesDirPath()},
 *       {@link #getMinecraftVersion()} — token substitution context for
 *       {@code {assets_root}} / {@code {natives}} / {@code {mc_version}}.
 *       Carried as {@link String} paths rather than directories because
 *       the directories may not exist yet on cold checkouts.</li>
 *   <li>{@link #getSourceRoots()} — the project's {@code main} source-set
 *       output dirs, materialized as a {@code FileCollection} so
 *       {@code {source_roots}} resolves against the post-evaluate state.</li>
 *   <li>{@link #getIdeMarkerFiles()} — the marker dirs/files the writers
 *       check ({@code .idea/}, {@code .project}, {@code .vscode/}). When
 *       any one materializes, the task picks it up on next run.</li>
 *   <li>{@link #getRootProjectDir()} / {@link #getProjectDir()} —
 *       {@code @Internal} layout pointers used by the writers to place
 *       output files; not real inputs.</li>
 * </ul>
 *
 * <h2>Outputs</h2>
 *
 * Per-spec, per-applicable-IDE: one file each under
 * {@code .idea/runConfigurations/}, {@code .eclipse/launches/}, and one
 * shared {@code .vscode/launch.json}. Computed lazily via
 * {@link #getEmittedFiles()}.
 *
 * <h2>Configuration cache</h2>
 *
 * The {@link RunConfigSpec} record is {@link java.io.Serializable} and
 * contains only CC-friendly values (lists, maps, strings, primitives).
 * The token substitution runs at task-execution time so the version
 * metadata read isn't materialized into the CC entry.
 */
public abstract class GenerateRunConfigsTask extends DefaultTask {

    @Input
    public abstract ListProperty<RunConfigSpec> getSpecs();

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getVersionMetadataFile();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getSourceRoots();

    @Input
    public abstract Property<String> getAssetsDirPath();

    @Input
    public abstract Property<String> getNativesDirPath();

    @Input
    public abstract Property<String> getMinecraftVersion();

    @Internal
    public abstract DirectoryProperty getRootProjectDir();

    @Internal
    public abstract DirectoryProperty getProjectDir();

    @Internal
    public abstract Property<String> getProjectName();

    @Internal
    public abstract Property<String> getIdeaModuleName();

    /**
     * IDE markers: list of marker file/dir paths that, when present,
     * change which files this task writes. NAME_ONLY sensitivity — we
     * only care about presence/absence, not contents.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.NAME_ONLY)
    @Optional
    public abstract ConfigurableFileCollection getIdeMarkerFiles();

    @OutputFiles
    public List<File> getEmittedFiles() {
        File rootDir = getRootProjectDir().get().getAsFile();
        File projDir = getProjectDir().get().getAsFile();
        List<IdeRunConfigWriter> writers = writers();
        List<File> outputs = new ArrayList<>();
        for (RunConfigSpec spec : getSpecs().get()) {
            for (IdeRunConfigWriter writer : writers) {
                Path p = writer.outputFor(rootDir, projDir, spec);
                if (p != null) {
                    outputs.add(p.toFile());
                }
            }
        }
        return outputs;
    }

    @TaskAction
    public void run() throws IOException {
        File rootDir = getRootProjectDir().get().getAsFile();
        File projDir = getProjectDir().get().getAsFile();
        File versionMeta = getVersionMetadataFile().get().getAsFile();
        File assets = new File(getAssetsDirPath().get());
        File natives = new File(getNativesDirPath().get());
        String mcVersion = getMinecraftVersion().get();
        org.gradle.api.file.FileCollection sourceRoots = getSourceRoots();

        List<IdeRunConfigWriter> writers = writers();
        List<RunConfigSpec> specs = getSpecs().get();

        if (specs.isEmpty()) {
            getLogger().info("generateRunConfigs: no run configs registered; nothing to write.");
            return;
        }

        boolean anyApplicable = false;
        for (IdeRunConfigWriter writer : writers) {
            if (writer.isApplicable(rootDir, projDir)) {
                anyApplicable = true;
                break;
            }
        }
        if (!anyApplicable) {
            getLogger().lifecycle(
                    "generateRunConfigs: no IDE marker found ({}/.idea/, {}/.project, {}/.vscode/);"
                            + " nothing to write. Open the project in IntelliJ / Eclipse / VS Code"
                            + " (or create one of those marker dirs) and re-run.",
                    rootDir, projDir, rootDir);
            return;
        }

        for (RunConfigSpec spec : specs) {
            IdeRunConfigWriter.ResolvedTokens tokens = resolveTokens(
                    spec, sourceRoots, assets, natives, versionMeta, mcVersion);
            for (IdeRunConfigWriter writer : writers) {
                if (!writer.isApplicable(rootDir, projDir)) {
                    continue;
                }
                writer.write(rootDir, projDir, spec, tokens);
            }
        }
    }

    /**
     * Resolve every {@code {token}} placeholder for one spec. Done once
     * per spec so all three IDE writers share the same resolved set.
     */
    static IdeRunConfigWriter.ResolvedTokens resolveTokens(
            RunConfigSpec spec,
            org.gradle.api.file.FileCollection sourceRoots,
            File assetsDir,
            File nativesDir,
            File versionMetadataFile,
            String minecraftVersion) {
        List<String> resolvedArgs = new ArrayList<>(spec.programArgTemplates().size());
        for (String t : spec.programArgTemplates()) {
            resolvedArgs.add(RunConfigTokens.substitute(
                    t, sourceRoots, assetsDir, nativesDir, versionMetadataFile, minecraftVersion));
        }
        List<String> resolvedJvm = new ArrayList<>(spec.jvmArgTemplates().size());
        for (String t : spec.jvmArgTemplates()) {
            resolvedJvm.add(RunConfigTokens.substitute(
                    t, sourceRoots, assetsDir, nativesDir, versionMetadataFile, minecraftVersion));
        }
        Map<String, String> resolvedEnv = new LinkedHashMap<>(spec.envTemplates().size());
        for (Map.Entry<String, String> e : spec.envTemplates().entrySet()) {
            resolvedEnv.put(e.getKey(), RunConfigTokens.substitute(
                    e.getValue(), sourceRoots, assetsDir, nativesDir, versionMetadataFile, minecraftVersion));
        }
        return new IdeRunConfigWriter.ResolvedTokens(resolvedArgs, resolvedJvm, resolvedEnv);
    }

    private static List<IdeRunConfigWriter> writers() {
        return List.of(
                new IntelliJRunConfigWriter(),
                new EclipseRunConfigWriter(),
                new VsCodeRunConfigWriter());
    }
}
