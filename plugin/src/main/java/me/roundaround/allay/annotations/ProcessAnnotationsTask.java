package me.roundaround.allay.annotations;

import com.google.gson.GsonBuilder;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the {@link ClassFileScanner} over the project's compiled classes
 * (Phase 8a) and writes the resolved {@link ScanResult} as JSON for
 * {@code populateModResources} to consume (SPEC §5.6, §6).
 *
 * <p>Output path: {@code {buildDir}/allay/annotations/out.json}.
 *
 * <p>Game-JAR scanning (for mixin env auto-detection from
 * {@code @Environment} — AL-017) is still deferred; that path needs a
 * refinement pass that overrides {@code mixinEnvOverrides} only when no
 * explicit {@code @MixinEnv} was set.
 *
 * <p>Library JAR scanning (AL-018, landed) folds the bundled library's
 * {@code @InjectedInterface} declarations into the consumer's manifest
 * so a multi-loader consumer that bundles a library shipping interface
 * injections (e.g. Trove's {@code LayoutElementExt} on
 * {@code AbstractWidget}) sees the injection in its own
 * {@code fabric.mod.json} / {@code interface_injections.json} without
 * having to redeclare it. The scan is deliberately narrow: it picks up
 * <em>only</em> the library's {@code @InjectedInterface} entries plus
 * the {@code @Mixin} declarations needed to resolve interface →
 * target. The library's own mixins are NOT folded into the consumer's
 * mixin-config generation — those mixins ship in the library's own
 * extracted-and-rewritten mixin config (SPEC §5.4 step 5), and the
 * library's {@code @Entrypoint} / {@code @Mod} annotations are
 * intentionally ignored (the consumer's entrypoint / FML class is the
 * canonical one).
 */
public abstract class ProcessAnnotationsTask extends DefaultTask {

    public ProcessAnnotationsTask() {
        setGroup("Allay");
        setDescription("Scans compiled classes for Allay's auto-registration annotations.");
    }

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getProjectClasses();

    /**
     * Library bundle JARs from the {@code {libId}Bundle} configuration
     * (AL-018). Each JAR is scanned in isolation; only the resolved
     * {@code @InjectedInterface} entries (interface FQN → target class
     * FQNs, resolved through the implementing mixin classes within the
     * same JAR) flow into the merged {@link ScanResult}'s
     * {@code injectedInterfaces} map. Empty when no library is opted
     * in.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getLibraryBundleJars();

    @OutputFile
    public abstract RegularFileProperty getOutputFile();

    @TaskAction
    public void process() throws IOException {
        ClassFileScanner scanner = new ClassFileScanner();
        for (File classDir : getProjectClasses().getFiles()) {
            if (classDir.exists()) {
                scanner.scan(classDir.toPath());
            }
        }

        ScanResult projectResult = scanner.build();
        ScanResult merged = projectResult;

        // AL-018: scan each library bundle JAR in its OWN scanner so the
        // library's @Mixin / @Entrypoint / @Mod entries don't leak into
        // the consumer's mixin config / entrypoint list / FML validation.
        // Only the resolved injected-interface map merges back — that's
        // the data the consumer's manifest needs to declare the
        // library's interface-injection targets.
        Map<String, List<String>> libraryInjectedInterfaces = new LinkedHashMap<>();
        for (File libJar : getLibraryBundleJars().getFiles()) {
            if (!libJar.isFile() || !libJar.getName().endsWith(".jar")) {
                continue;
            }
            ClassFileScanner libScanner = new ClassFileScanner();
            libScanner.scan(libJar.toPath());
            ScanResult libResult = libScanner.build();
            for (Map.Entry<String, List<String>> entry : libResult.injectedInterfaces().entrySet()) {
                libraryInjectedInterfaces.computeIfAbsent(entry.getKey(), k -> new java.util.ArrayList<>())
                        .addAll(entry.getValue());
            }
        }
        if (!libraryInjectedInterfaces.isEmpty()) {
            Map<String, List<String>> mergedInjected = new LinkedHashMap<>(projectResult.injectedInterfaces());
            for (Map.Entry<String, List<String>> entry : libraryInjectedInterfaces.entrySet()) {
                // Library entries augment rather than replace — a consumer
                // mod that itself declares @InjectedInterface on the same
                // FQN merges the target sets.
                java.util.LinkedHashSet<String> union = new java.util.LinkedHashSet<>(
                        mergedInjected.getOrDefault(entry.getKey(), List.of()));
                union.addAll(entry.getValue());
                mergedInjected.put(entry.getKey(), List.copyOf(union));
            }
            merged = new ScanResult(
                    projectResult.entrypoints(),
                    projectResult.mixins(),
                    java.util.Collections.unmodifiableMap(mergedInjected),
                    projectResult.modAnnotations());
        }

        Path output = getOutputFile().get().getAsFile().toPath();
        Files.createDirectories(output.getParent());
        String json = new GsonBuilder().setPrettyPrinting().create().toJson(merged);
        Files.writeString(output, json);

        getLogger().lifecycle("Annotations: {} entrypoints, {} mixins, {} injected interfaces",
                merged.entrypoints().values().stream().mapToInt(List::size).sum(),
                merged.mixins().size(),
                merged.injectedInterfaces().size());
    }
}
