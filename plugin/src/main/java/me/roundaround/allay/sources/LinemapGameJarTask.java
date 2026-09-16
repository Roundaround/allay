package me.roundaround.allay.sources;

import me.roundaround.allay.game.SharedCacheGuard;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Produces {@code <game jar>-linemapped.jar}: the game jar with every class's
 * LineNumberTable rewritten to the decompiled sources' lines (Loom's
 * {@code -linemapped.jar}). Each class looks up the line map dumped into its
 * source entry's zip extra field by {@code genGameSources}; classes whose
 * source entry carries no map are copied untouched. Lives in the shared game
 * cache, so it is fingerprint-guarded like the merge it derives from.
 */
public abstract class LinemapGameJarTask extends DefaultTask {
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getGameJar();

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getSourcesJar();

    @OutputFile
    public abstract RegularFileProperty getLinemappedJar();

    @TaskAction
    public void linemap() throws IOException {
        Path gameJar = getGameJar().get().getAsFile().toPath();
        Path sourcesJar = getSourcesJar().get().getAsFile().toPath();
        Path outJar = getLinemappedJar().get().getAsFile().toPath();
        Files.createDirectories(outJar.getParent());
        String fingerprint = "linemap|game=" + SharedCacheGuard.inputId(gameJar)
                + "|sources=" + SharedCacheGuard.inputId(sourcesJar);
        if (SharedCacheGuard.isFresh(outJar, fingerprint)) {
            getLogger().lifecycle("Allay: reusing cached line-mapped game JAR from the shared cache → {}",
                    outJar.getFileName());
            return;
        }
        SharedCacheGuard.invalidate(outJar);

        Map<String, Map<Integer, Integer>> lineMaps = new HashMap<>();
        try (ZipFile sources = new ZipFile(sourcesJar.toFile())) {
            sources.stream()
                    .filter(e -> e.getName().endsWith(".java"))
                    .forEach(e -> lineMaps.put(e.getName(), LineNumberRemapper.decodeLineMap(e.getExtra())));
        }

        int remapped = 0;
        Path tmp = outJar.resolveSibling(outJar.getFileName() + ".tmp");
        try (ZipInputStream in = new ZipInputStream(new BufferedInputStream(Files.newInputStream(gameJar)));
             ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                byte[] bytes = in.readAllBytes();
                if (entry.getName().endsWith(".class")) {
                    Map<Integer, Integer> map = lineMaps.get(sourceEntryFor(entry.getName(), bytes));
                    if (map != null && !map.isEmpty()) {
                        bytes = LineNumberRemapper.remap(bytes, map);
                        remapped++;
                    }
                }
                ZipEntry copy = new ZipEntry(entry.getName());
                copy.setTime(entry.getTime());
                out.putNextEntry(copy);
                out.write(bytes);
                out.closeEntry();
            }
        }
        Files.move(tmp, outJar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        SharedCacheGuard.markFresh(outJar, fingerprint);
        getLogger().lifecycle("Allay: line-mapped {} classes onto the decompiled sources → {}",
                remapped, outJar.getFileName());
    }

    // The source entry is the package dir plus the class file's SourceFile attribute
    // (inner classes share their outer class's file); fall back to the outermost name.
    private static String sourceEntryFor(String classEntry, byte[] bytes) {
        String[] sourceFile = new String[1];
        try {
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public void visitSource(String source, String debug) {
                    sourceFile[0] = source;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (RuntimeException ignored) {
            // unreadable class: leave it unmapped
        }
        int slash = classEntry.lastIndexOf('/');
        String dir = slash < 0 ? "" : classEntry.substring(0, slash + 1);
        if (sourceFile[0] != null) {
            return dir + sourceFile[0];
        }
        String simple = classEntry.substring(slash + 1, classEntry.length() - ".class".length());
        int dollar = simple.indexOf('$');
        return dir + (dollar < 0 ? simple : simple.substring(0, dollar)) + ".java";
    }

}
