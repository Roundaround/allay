package me.roundaround.allay.annotations;

import com.google.gson.GsonBuilder;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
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
import java.util.Set;

/**
 * Runs the {@link ClassFileScanner} over the project's compiled classes
 * and writes the resolved {@link ScanResult} as JSON for
 * {@code populateModResources} to consume (SPEC §5.6, §6).
 *
 * <p>Output path: {@code {buildDir}/allay/annotations/out.json}.
 *
 * <p>Game-JAR scanning (AL-017) refines mixin envs from the loader's
 * env-strip annotations on the mixin's target classes. When
 * {@link #getGameClientJar()} is set, the task scans only the classes any
 * project mixin actually targets — full-JAR walks would be wasted work —
 * and feeds the resolved map into
 * {@link ClassFileScanner#build(java.util.function.Function)} so the
 * consensus rule (all targets agree → use that env; any disagreement /
 * unannotated target → common) drives every mixin that doesn't carry an
 * explicit {@code @MixinEnv} override. The substrate accepts both Fabric's
 * {@code @Environment} and NeoForge / Forge's {@code @OnlyIn}; today's raw
 * Mojang JAR carries neither and refinement is a no-op, but the
 * implementation is loader-agnostic so a later swap to a loader-annotated
 * game-JAR source (e.g. AL-015's interface-injection-patched JAR) lights
 * env detection up without touching the scanner.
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

    /**
     * AL-017: the Minecraft client JAR resolved by {@code fetchGameJars}.
     * Optional — when unset (e.g. unit tests, or a future config that
     * doesn't wire game artifacts) the env-refinement pass is skipped and
     * every non-overridden mixin defaults to common. The client JAR
     * superset-contains every common class the server JAR carries, so a
     * second {@code gameServerJar} input would be redundant.
     */
    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getGameClientJar();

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

        // AL-017: refine non-overridden mixin envs from the game JAR's env-strip
        // annotations. Done BEFORE build() so the consensus rule has data to work
        // with on the first (and only) build call.
        Map<String, String> gameClassEnv = scanGameClassesIfPresent(scanner.getMixinTargets());
        ScanResult projectResult = scanner.build(gameClassEnv::get);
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
                    projectResult.modAnnotations(),
                    projectResult.datagenProviders(),
                    projectResult.clientGameTests(),
                    projectResult.serverGameTests(),
                    projectResult.onlyGameTests(),
                    projectResult.disabledGameTests());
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

    private Map<String, String> scanGameClassesIfPresent(Set<String> targets) throws IOException {
        if (targets.isEmpty() || !getGameClientJar().isPresent()) {
            return Map.of();
        }
        File jar = getGameClientJar().getAsFile().get();
        if (!jar.isFile()) {
            return Map.of();
        }
        return ClassFileScanner.scanGameClassesForEnv(jar.toPath(), targets);
    }
}
