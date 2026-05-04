package me.roundaround.allay.variants;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Set;

import me.roundaround.allay.util.Util;

/**
 * Produces one binary + one sources JAR per non-BASE variant under
 * {@code {buildDir}/variants/} (SPEC §5.10). For each variant:
 *
 * <ol>
 *   <li>Copy the input jar / sources jar to
 *       {@code {output}/{base}-{variant}.jar} (or
 *       {@code -{variant}-sources.jar} for sources).</li>
 *   <li>Open the copy as a zip filesystem and apply per-variant rewrites:
 *     <ul>
 *       <li>Mod manifest at {@link #getModManifestPath()} — VariantManifestUpdater
 *           dispatched on {@link #getLoaderId()} (Fabric JSON / TOML for
 *           NeoForge+Forge). Sources JAR usually has no manifest, so this
 *           is no-op for sources.</li>
 *       <li>{@code META-INF/MANIFEST.MF} — set/replace
 *           {@code Allay-Variant: {variant}}. Binary JAR only.</li>
 *       <li>{@code Constants.class} — bytecode rewrite of the
 *           {@code ACTIVE_VARIANT} GETSTATIC via {@link ConstantsClassRewriter}.
 *           Warns but does not fail when missing (e.g. tree-shaken out).
 *           Binary JAR only.</li>
 *       <li>{@code Constants.java} — textual rewrite of the
 *           {@code ACTIVE_VARIANT} initializer's right-hand side via
 *           {@link ConstantsSourceRewriter}. Sources JAR only.</li>
 *     </ul>
 *   </li>
 * </ol>
 *
 * <p>BASE is intentionally absent: the canonical {@code jar} / {@code sourcesJar}
 * outputs ARE the BASE variant. The configurator skips registering this task
 * when no user-declared variants exist, so the BASE-only case does no work.
 */
public abstract class VariantJarsTask extends DefaultTask {

    public VariantJarsTask() {
        setGroup("Allay");
        setDescription("Produces variant JARs (one per non-BASE variant) by patching copies of the base JAR/sources.");
    }

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getInputJar();

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getInputSourcesJar();

    @Input
    public abstract SetProperty<String> getVariantNames();

    @Input
    public abstract Property<String> getLoaderId();

    @Input
    public abstract Property<String> getModManifestPath();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void generate() throws IOException {
        Path outputDir = getOutputDirectory().get().getAsFile().toPath();
        Files.createDirectories(outputDir);

        Path inputJar = getInputJar().get().getAsFile().toPath();
        Path inputSourcesJar = getInputSourcesJar().get().getAsFile().toPath();
        String binaryBase = stripSuffix(inputJar.getFileName().toString(), ".jar");
        String sourcesBase = stripSuffix(inputSourcesJar.getFileName().toString(), "-sources.jar");

        VariantManifestUpdater manifestUpdater = manifestUpdaterFor(getLoaderId().get());
        String manifestRelative = getModManifestPath().get();

        Set<String> variants = getVariantNames().get();
        for (String variant : variants) {
            String variantConstantName = Util.toUpperSnakeCase(variant);

            // --- Binary JAR ---
            Path binaryOut = outputDir.resolve(binaryBase + "-" + variant + ".jar");
            Files.copy(inputJar, binaryOut, StandardCopyOption.REPLACE_EXISTING);
            patchBinaryJar(binaryOut, variant, variantConstantName, manifestUpdater, manifestRelative);

            // --- Sources JAR ---
            Path sourcesOut = outputDir.resolve(sourcesBase + "-" + variant + "-sources.jar");
            Files.copy(inputSourcesJar, sourcesOut, StandardCopyOption.REPLACE_EXISTING);
            patchSourcesJar(sourcesOut, variantConstantName);
        }

        getLogger().lifecycle("Variant JARs: produced {} binary + {} sources JAR(s) for variants {}",
                variants.size(), variants.size(), variants);
    }

    private void patchBinaryJar(Path jarPath, String variantName, String variantConstantName,
                                VariantManifestUpdater manifestUpdater, String manifestRelative)
            throws IOException {
        try (FileSystem fs = openZip(jarPath)) {
            // Manifest update (Fabric JSON or NeoForge/Forge TOML).
            if (manifestUpdater != null) {
                Path manifestEntry = fs.getPath(manifestRelative);
                if (Files.exists(manifestEntry)) {
                    String original = Files.readString(manifestEntry, StandardCharsets.UTF_8);
                    String updated = manifestUpdater.update(original, variantName);
                    Files.writeString(manifestEntry, updated, StandardCharsets.UTF_8);
                }
            }

            // META-INF/MANIFEST.MF — set/replace Allay-Variant.
            Path manifestMf = fs.getPath("META-INF/MANIFEST.MF");
            if (Files.exists(manifestMf)) {
                String content = Files.readString(manifestMf, StandardCharsets.UTF_8);
                content = upsertManifestAttribute(content, "Allay-Variant", variantName);
                Files.writeString(manifestMf, content, StandardCharsets.UTF_8);
            }

            // Constants.class rewrite — find the file by walking; the package may differ
            // per consumer ({groupId}.{modId-as-dots}.generated.Constants).
            Path constantsClass = findFileByName(fs.getPath("/"), "Constants.class");
            if (constantsClass != null) {
                byte[] original = Files.readAllBytes(constantsClass);
                byte[] rewritten = ConstantsClassRewriter.rewrite(original, variantConstantName);
                Files.write(constantsClass, rewritten);
            } else {
                getLogger().warn(
                        "Variant {}: Constants.class not found in {}; ACTIVE_VARIANT bytecode rewrite skipped.",
                        variantName, jarPath.getFileName());
            }
        }
    }

    private void patchSourcesJar(Path jarPath, String variantConstantName) throws IOException {
        try (FileSystem fs = openZip(jarPath)) {
            Path constantsJava = findFileByName(fs.getPath("/"), "Constants.java");
            if (constantsJava != null) {
                String original = Files.readString(constantsJava, StandardCharsets.UTF_8);
                String rewritten = ConstantsSourceRewriter.rewrite(original, variantConstantName);
                Files.writeString(constantsJava, rewritten, StandardCharsets.UTF_8);
            }
        }
    }

    private static FileSystem openZip(Path zip) throws IOException {
        URI uri = URI.create("jar:" + zip.toUri());
        return FileSystems.newFileSystem(uri, Map.of());
    }

    /**
     * Walk the zip filesystem to find any file with the given name. The
     * Constants source/class lives under the consumer mod's generated
     * package, which Allay doesn't pin at this layer — easier to find by
     * filename than to recompute the path.
     */
    private static Path findFileByName(Path root, String filename) throws IOException {
        try (var walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().equals(filename))
                    .findFirst()
                    .orElse(null);
        }
    }

    /**
     * Set or replace a MANIFEST.MF attribute. The MF format is line-based
     * with {@code Name: value} pairs; we do a line-by-line scan and
     * replace the matching key, or append before the trailing blank line
     * if missing. Avoids pulling in {@link java.util.jar.Manifest}, which
     * is finicky about main-attribute ordering and can rewrite unrelated
     * fields' line wrapping.
     */
    static String upsertManifestAttribute(String mf, String key, String value) {
        String separator = mf.contains("\r\n") ? "\r\n" : "\n";
        String prefix = key + ":";
        StringBuilder out = new StringBuilder();
        boolean replaced = false;
        for (String line : mf.split("\\R", -1)) {
            if (!replaced && line.startsWith(prefix)) {
                out.append(key).append(": ").append(value).append(separator);
                replaced = true;
            } else {
                out.append(line).append(separator);
            }
        }
        if (!replaced) {
            // Insert before the final blank line that MF files end with.
            String result = out.toString();
            if (result.endsWith(separator + separator)) {
                result = result.substring(0, result.length() - separator.length());
            }
            result += key + ": " + value + separator + separator;
            return result;
        }
        return out.toString();
    }

    private static String stripSuffix(String s, String suffix) {
        return s.endsWith(suffix) ? s.substring(0, s.length() - suffix.length()) : s;
    }

    /**
     * Pick the variant manifest updater for the active loader. Returns null
     * for unsupported loaders (currently Quilt) — variantJars then skips
     * the manifest step but still does the Constants rewrites + Allay-Variant
     * MF attribute.
     */
    private static VariantManifestUpdater manifestUpdaterFor(String loaderId) {
        return switch (loaderId) {
            case "fabric" -> new FabricVariantManifestUpdater();
            case "neoforge", "forge" -> new TomlVariantManifestUpdater();
            // case "quilt" -> new FabricVariantManifestUpdater();   // Quilt is JSON; could share
            default -> null;
        };
    }
}
