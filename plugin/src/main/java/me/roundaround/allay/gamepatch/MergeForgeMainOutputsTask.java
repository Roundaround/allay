package me.roundaround.allay.gamepatch;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Mirror the consumer's main source-set output directories
 * ({@code build/classes/<lang>/main} + {@code build/resources/main})
 * into a single merged directory so Forge's runClient JavaExec
 * classpath can carry one entry per logical source set instead of two.
 *
 * <h2>Why this exists</h2>
 *
 * Forge's BootstrapLauncher feeds each {@code java.class.path} entry to
 * JPMS module resolution as its own {@code SecureJar}, with auto-module
 * names derived from each entry's filename. Standard Gradle output splits
 * a source set's compiled classes ({@code build/classes/java/<name>})
 * from its processed resources ({@code build/resources/<name>}); both
 * directories' leaf segment is the same source-set name (literally
 * {@code main} for the main source set), so both become auto-modules
 * named {@code main}. Add the consumer's mods.toml-bearing
 * {@code build/resources/main} discovery as a separate
 * {@code examplemod}-named module via {@code ClasspathLocator}, and JPMS
 * bails with
 * {@code ResolutionException: Module examplemod contains package
 * com.example.examplemod.forge.platform, module main exports package
 * com.example.examplemod.forge.platform to examplemod}.
 *
 * <p>The fix mirrors what FG6 normally does invisibly: collapse the two
 * source-set output dirs into one classpath entry. Allay does this with
 * an explicit task that copies both inputs into
 * {@code .gradle/allay/loader/forge-main-merged/}, paired with a
 * {@code RunConfigConfigurator} carve-out that replaces the consumer's
 * classesDirs + resourcesDir on the Forge JavaExec classpath with the
 * merged dir. Net result: one classpath entry → one auto-module
 * {@code forge-main-merged} → no split-package collision with the
 * discovered {@code examplemod} mod-file module.
 *
 * <h2>Why not a BootstrapClasspathModifier</h2>
 *
 * The {@code net.minecraftforge.bootstrap.api.BootstrapClasspathModifier}
 * SPI's javadoc invites exactly this use case, but its merge runs at JVM
 * startup by unioning multiple Paths into one {@code SecureJar} via
 * cpw.mods.jarhandling. Forge's {@code ClasspathLocator} then scans the
 * resulting classloader, converts each manifest URL to a Path via
 * {@code Path.of(URI.create(unionUri))}, and tries
 * {@code SecureJar.from(thatPath)} — which fails with
 * {@code IllegalArgumentException: : Invalid module name: '' is not a
 * Java identifier} because the union filesystem's root path doesn't
 * yield a derivable module name. An on-disk copy sidesteps the union
 * filesystem entirely.
 *
 * <h2>Caching</h2>
 *
 * Inputs are {@code build/classes/<lang>/main} (multiple dirs across
 * compiled languages) + {@code build/resources/main}. Gradle's
 * {@code @InputFiles} fingerprinting plus the task's {@code @OutputDirectory}
 * give incremental rebuilds: the merge re-runs only when one of the
 * source-set output dirs changes, and the JavaExec classpath sees the
 * same merged path on each run so the dev classloader's cache stays
 * warm.
 */
public abstract class MergeForgeMainOutputsTask extends DefaultTask {

    public MergeForgeMainOutputsTask() {
        setGroup("Allay");
        setDescription(
                "Mirror the consumer's main source-set output (build/classes + build/resources) "
                        + "into a single merged directory, so Forge's BootstrapLauncher JPMS scan "
                        + "sees one auto-module instead of two same-named ones. AL-043.");
    }

    /**
     * Source-set output dirs to mirror. Wired by the configurator to
     * the consumer's main source set's {@code classesDirs} +
     * {@code resourcesDir}. Each directory is treated as a root whose
     * full subtree gets mirrored into {@link #getMergedDirectory()}.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getInputDirectories();

    @OutputDirectory
    public abstract DirectoryProperty getMergedDirectory();

    @TaskAction
    public void merge() throws IOException {
        Path output = getMergedDirectory().get().getAsFile().toPath();
        // Wipe-and-rewrite — simpler than trying to track which inputs
        // were removed from the previous run, and Gradle's
        // @InputFiles/@OutputDirectory pairing already makes this
        // incremental at the task level (no rerun when inputs unchanged).
        if (Files.exists(output)) {
            deleteRecursively(output);
        }
        Files.createDirectories(output);

        Set<Path> sourceDirs = new LinkedHashSet<>();
        for (java.io.File f : getInputDirectories().getFiles()) {
            if (f.isDirectory()) {
                sourceDirs.add(f.toPath());
            }
        }

        int filesCopied = 0;
        for (Path source : sourceDirs) {
            filesCopied += mirrorInto(source, output);
        }

        getLogger().lifecycle(
                "Allay: merged {} source-set output dir(s) into {} ({} files)",
                sourceDirs.size(), output.getFileName(), filesCopied);
    }

    /**
     * Mirror every file under {@code source} into {@code target},
     * creating intermediate directories on demand. File collisions
     * (same relative path in two source dirs) keep the LATER source's
     * copy — the iteration order in {@link #merge()} follows
     * {@link #getInputDirectories()}'s declaration order, which the
     * configurator orders {@code classesDirs} first then
     * {@code resourcesDir}; collisions in practice are vanishingly
     * rare (META-INF/MANIFEST.MF is the only file Gradle writes to
     * both, and Gradle's stub manifest is byte-equivalent across the
     * two outputs) so the strategy is fine in practice.
     */
    private static int mirrorInto(Path source, Path target) throws IOException {
        int[] count = {0};
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Path rel = source.relativize(dir);
                Files.createDirectories(target.resolve(rel.toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Path rel = source.relativize(file);
                Path dest = target.resolve(rel.toString());
                Files.createDirectories(dest.getParent() == null ? target : dest.getParent());
                Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
                count[0]++;
                return FileVisitResult.CONTINUE;
            }
        });
        return count[0];
    }

    private static void deleteRecursively(Path root) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (exc != null) throw new UncheckedIOException(exc);
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
