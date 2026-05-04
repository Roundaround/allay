package me.roundaround.allay.injections;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Developer-invoked task that scans source files for
 * {@code @InjectedInterface} + {@code @Mixin} declarations, resolves the
 * {@code interface → target} relationships, and writes them into the
 * source mod manifest's interface-injection section (SPEC §5.13).
 *
 * <p>Source-tree scanning (not bytecode) is intentional: compilation
 * depends on the interface-injection patch having been applied to the
 * game JAR (so referenced injected methods exist on game classes), but
 * interface injection is declared in the manifest, which would otherwise
 * be generated post-compilation. Scanning sources sidesteps the
 * chicken-and-egg.
 *
 * <p>This task <strong>mutates source files in place</strong> — the user
 * runs it manually after adding {@code @InjectedInterface}s, then commits
 * the updated manifest. There is no caching contract: outputs are not
 * declared because the only output is the source file mutation, and we
 * want every invocation to re-read source state.
 *
 * <p>Per-loader dispatch: only Fabric is implemented. NeoForge/Forge/Quilt
 * have placeholder stubs in {@link #updaterFor} that warn-and-skip until
 * the per-loader source-manifest layout is verified against a real
 * consumer.
 */
public abstract class UpdateInterfaceInjectionsTask extends DefaultTask {

    public UpdateInterfaceInjectionsTask() {
        setGroup("Allay");
        setDescription(
                "Scan source files for @InjectedInterface and @Mixin annotations and "
                        + "update the source mod manifest with the resolved "
                        + "(interface → target) entries.");
    }

    /**
     * Java source roots to scan. Wired to the main source set's
     * {@code java.srcDirs} by the configurator. Non-existent directories
     * are skipped silently; missing entries don't fail the task.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getSourceRoots();

    /**
     * Project resources directory the source manifest lives under (e.g.
     * {@code src/main/resources}). The active loader's
     * {@link #getModManifestPath()} is resolved relative to this. Optional
     * because barebones projects without a resources dir log a clear
     * "no manifest found" message rather than failing.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    @Optional
    public abstract DirectoryProperty getProjectResourcesDir();

    /**
     * Active loader id. Drives the per-loader {@link SourceManifestUpdater}
     * dispatch.
     */
    @Input
    public abstract Property<String> getLoaderId();

    /**
     * JAR-internal path the loader expects its mod manifest at — e.g.
     * {@code fabric.mod.json} for Fabric, {@code META-INF/neoforge.mods.toml}
     * for NeoForge. From {@code LoaderProfile.modManifestPath()}.
     */
    @Input
    public abstract Property<String> getModManifestPath();

    @TaskAction
    public void update() throws IOException {
        List<SourceFileScanner.ScanResult> scanned = new ArrayList<>();
        for (java.io.File srcDir : getSourceRoots().getFiles()) {
            if (!srcDir.isDirectory()) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(srcDir.toPath())) {
                for (Path file : (Iterable<Path>) walk::iterator) {
                    if (!Files.isRegularFile(file) || !file.toString().endsWith(".java")) {
                        continue;
                    }
                    String content = Files.readString(file, StandardCharsets.UTF_8);
                    scanned.add(SourceFileScanner.scan(content));
                }
            }
        }

        TreeMap<String, TreeSet<String>> resolved = InterfaceInjectionResolver.resolve(scanned);

        getLogger().lifecycle(
                "Allay: scanned {} source file(s); resolved {} interface(s) targeting {} class(es)",
                scanned.size(),
                resolved.size(),
                resolved.values().stream().mapToInt(TreeSet::size).sum());
        for (var entry : resolved.entrySet()) {
            getLogger().lifecycle("  {} -> {}", entry.getKey(), entry.getValue());
        }

        SourceManifestUpdater updater = updaterFor(getLoaderId().get());
        if (updater == null) {
            // The only path that lands here is an unrecognized loader id —
            // Fabric, NeoForge, Forge are all wired. (Quilt is a stretch goal
            // that lands separately.)
            getLogger().warn(
                    "Allay: no source-manifest updater available for loader '{}'. "
                            + "Skipping the manifest write — the {} resolved entries above can be added manually.",
                    getLoaderId().get(), resolved.size());
            return;
        }

        Path manifestPath = locateSourceManifest();
        if (manifestPath == null) {
            if (!resolved.isEmpty()) {
                getLogger().warn(
                        "Allay: no '{}' found in src/main/resources — cannot persist the {} resolved interface-injection entries.",
                        getModManifestPath().get(), resolved.size());
            }
            return;
        }

        String original = Files.readString(manifestPath, StandardCharsets.UTF_8);
        SourceManifestUpdater.UpdateResult result = updater.update(original, resolved);
        boolean manifestChanged = !result.manifestContent().equals(original);

        Path resourcesRoot = resolveResourcesRoot(manifestPath);

        if (manifestChanged) {
            String updated = result.manifestContent();
            // Preserve the original line separator so the diff stays clean for
            // editors / source control on systems with non-LF line endings.
            String lineSep = detectLineSeparator(original);
            if (!lineSep.equals("\n")) {
                updated = updated.replace("\n", lineSep);
            }
            if (!updated.endsWith(lineSep)) {
                updated = updated + lineSep;
            }
            Files.writeString(manifestPath, updated, StandardCharsets.UTF_8);
            getLogger().lifecycle(
                    "Allay: updated {} with {} interface-injection entries.",
                    manifestPath.getFileName(), resolved.size());
        } else if (allSidecarsAlreadyMatch(result.sidecars(), resourcesRoot)) {
            getLogger().lifecycle(
                    "Allay: source manifest and sidecar(s) already match resolved entries; no changes written.");
            return;
        }

        // Apply sidecar writes/deletes (NeoForge/Forge ship the injection map
        // as a sidecar JSON file referenced from the TOML manifest).
        for (SourceManifestUpdater.SidecarFile sidecar : result.sidecars()) {
            Path target = resourcesRoot.resolve(sidecar.relativePath());
            if (sidecar.isDelete()) {
                if (Files.exists(target)) {
                    Files.delete(target);
                    getLogger().lifecycle("Allay: removed empty interface-injection sidecar {}",
                            target.getFileName());
                }
                continue;
            }
            Files.createDirectories(target.getParent() == null ? target : target.getParent());
            Files.writeString(target, sidecar.content(), StandardCharsets.UTF_8);
            getLogger().lifecycle(
                    "Allay: wrote interface-injection sidecar {} ({} entries)",
                    target.getFileName(), resolved.size());
        }

        getLogger().lifecycle(
                "Note: when patchGameJarForInjection is wired (currently deferred), "
                        + "this task should also invalidate the patched-JAR cache. For now, "
                        + "the next build picks up the manifest change automatically.");
    }

    /**
     * Returns true when the file at {@code path} exists and its content
     * exactly matches {@code expected}. Used to detect "no-op" runs where
     * both the manifest and the sidecar are already up to date.
     */
    private static boolean fileMatches(Path path, String expected) {
        try {
            return Files.isRegularFile(path)
                    && Files.readString(path, StandardCharsets.UTF_8).equals(expected);
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Walk up from the manifest file by the number of segments in
     * {@link #getModManifestPath()} to recover the resources root the
     * sidecar paths are relative to. For Fabric this is just the manifest's
     * parent (one segment, {@code fabric.mod.json}); for NeoForge this is
     * one level above {@code META-INF/}.
     */
    private Path resolveResourcesRoot(Path manifestPath) {
        Path root = manifestPath.getParent();
        String relativeModManifest = getModManifestPath().get();
        for (int i = 0; i < relativeModManifest.split("/").length - 1; i++) {
            root = root.getParent();
        }
        return root;
    }

    /**
     * Returns true when every requested write sidecar is already present
     * with matching content. Delete-sidecars don't participate — they're
     * always processed when present.
     */
    private static boolean allSidecarsAlreadyMatch(
            List<SourceManifestUpdater.SidecarFile> sidecars, Path resourcesRoot) {
        for (SourceManifestUpdater.SidecarFile sidecar : sidecars) {
            if (sidecar.isDelete()) {
                return false;
            }
            if (!fileMatches(resourcesRoot.resolve(sidecar.relativePath()), sidecar.content())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Walk the project resources dir for the active loader's manifest
     * file. Returns {@code null} if the resources dir is unset or the
     * manifest doesn't exist.
     */
    private Path locateSourceManifest() {
        if (!getProjectResourcesDir().isPresent()) {
            return null;
        }
        Path candidate = getProjectResourcesDir().get().getAsFile().toPath()
                .resolve(getModManifestPath().get());
        return Files.isRegularFile(candidate) ? candidate : null;
    }

    /**
     * Per-loader dispatch. Fabric, NeoForge, and Forge are first-class.
     * Quilt is the only stretch loader and isn't wired yet — it returns
     * {@code null} so the task logs a clear "not wired" warning and skips
     * the write step (resolved entries still print at lifecycle level so
     * the consumer can hand-add them).
     */
    private static SourceManifestUpdater updaterFor(String loaderId) {
        return switch (loaderId) {
            case "fabric" -> new FabricSourceManifestUpdater();
            // NeoForge and Forge share the TOML manifest contract — both use
            // an `interfaceInjections = "..."` key in [[mods]] pointing at a
            // sidecar JSON file with the same shape Fabric's loom uses
            // (target → interfaces, slashed names).
            case "neoforge", "forge" -> new TomlSourceManifestUpdater();
            // Quilt: stretch goal — wires similarly to Fabric (different key,
            // same JSON shape) but isn't validated yet.
            default -> null;
        };
    }

    private static String detectLineSeparator(String content) {
        if (content == null || content.isEmpty()) {
            return System.lineSeparator();
        }
        if (content.contains("\r\n")) return "\r\n";
        if (content.contains("\r")) return "\r";
        return "\n";
    }
}
