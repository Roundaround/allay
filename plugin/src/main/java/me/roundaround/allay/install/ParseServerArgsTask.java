package me.roundaround.allay.install;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parse a NeoForge / Forge {@code --installServer} launch argfile (the
 * loader's generated {@code libraries/.../unix_args.txt}) into the same
 * manifest + classpath-list shape {@link ParseLaunchProfileTask} emits for
 * the client, so the {@code runServer} JavaExec wiring can consume both
 * uniformly.
 *
 * <p>Unlike the client install — which writes a Mojang-launcher
 * {@code versions/<id>/<id>.json} — the server install lays its launch
 * recipe out as a {@code @argfile} (the {@code run.sh} does {@code java
 * @user_jvm_args.txt @libraries/.../unix_args.txt "$@"}). The argfile is a
 * flat JVM command line: {@code [jvm args...] -classpath <cp> <mainClass>
 * [program args...]}, e.g.
 *
 * <pre>
 * --add-opens java.base/java.lang.invoke=ALL-UNNAMED
 * -DlibraryDirectory=libraries
 * -classpath
 * libraries/a.jar:libraries/b.jar:...
 * net.neoforged.fml.startup.Server
 * --fml.neoForgeVersion 26.1.2.66-beta ...
 * </pre>
 *
 * Every path in it is relative to the install dir; this task absolutizes
 * them (the run task's working dir is the consumer's {@code run/}, not the
 * install dir) and splits {@code --flag value} pairs back into discrete
 * tokens. The client-stripped patched server jar is NOT on the classpath —
 * FML resolves it from {@code -DlibraryDirectory} at runtime.
 */
public abstract class ParseServerArgsTask extends DefaultTask {

    // java(1) options that consume the following token as a value, so the
    // first *bare* token that is the main class isn't confused with an
    // option value like `java.base/...=ALL-UNNAMED`.
    private static final Set<String> VALUE_FLAGS = Set.of(
            "--add-opens", "--add-exports", "--add-modules", "--add-reads", "--patch-module");
    // Options whose value is a path list (the run classpath / module path).
    private static final Set<String> CLASSPATH_FLAGS = Set.of(
            "-classpath", "-cp", "--class-path", "-p", "--module-path", "--upgrade-module-path");

    public ParseServerArgsTask() {
        setDescription(
                "Parse the loader's --installServer launch argfile (unix_args.txt) into a "
                        + "manifest + classpath list for the runServer JavaExec.");
    }

    /** Server install directory written by {@link InstallLoaderHeadlessTask} (server mode). */
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getInstallDirectory();

    /**
     * Install-relative path to the loader's launch argfile, e.g.
     * {@code libraries/net/neoforged/neoforge/<ver>/unix_args.txt}. Built
     * in {@code LoaderInstallConfigurator} so the task stays loader-agnostic.
     */
    @Input
    public abstract Property<String> getArgfileRelativePath();

    @OutputFile
    public abstract RegularFileProperty getManifestFile();

    @OutputFile
    public abstract RegularFileProperty getClasspathFile();

    @TaskAction
    public void parse() throws IOException {
        Path installDir = getInstallDirectory().get().getAsFile().toPath().toAbsolutePath();
        Path argfile = installDir.resolve(getArgfileRelativePath().get());
        if (!Files.isRegularFile(argfile)) {
            throw new IOException("Allay: server launch argfile not found at " + argfile
                    + " — did --installServer run for this loader/version?");
        }

        String[] tokens = Files.readString(argfile).trim().split("\\s+");

        List<String> jvmArgs = new ArrayList<>();
        List<String> classpath = new ArrayList<>();
        List<String> gameArgs = new ArrayList<>();
        String mainClass = null;

        int i = 0;
        while (i < tokens.length) {
            String t = tokens[i];
            if (t.isEmpty()) {
                i++;
            } else if (CLASSPATH_FLAGS.contains(t) && i + 1 < tokens.length) {
                for (String entry : tokens[i + 1].split(":")) {
                    if (!entry.isBlank()) {
                        classpath.add(absolutize(installDir, entry));
                    }
                }
                i += 2;
            } else if (VALUE_FLAGS.contains(t) && i + 1 < tokens.length) {
                jvmArgs.add(t);
                jvmArgs.add(tokens[i + 1]);
                i += 2;
            } else if (t.startsWith("-")) {
                jvmArgs.add(rewriteRelativeProperty(installDir, t));
                i++;
            } else {
                // First bare token is the main class; everything after is
                // the program (game) args.
                mainClass = t;
                for (int j = i + 1; j < tokens.length; j++) {
                    gameArgs.add(tokens[j]);
                }
                break;
            }
        }

        if (mainClass == null) {
            throw new IOException("Allay: could not find a main class in server argfile " + argfile);
        }

        Path manifestPath = getManifestFile().get().getAsFile().toPath();
        Files.createDirectories(manifestPath.getParent());
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        Files.writeString(manifestPath, gson.toJson(Map.of(
                "mainClass", mainClass,
                "jvmArgs", jvmArgs,
                "gameArgs", gameArgs,
                "classpath", classpath,
                // The patched server MC is resolved by FML via -DlibraryDirectory,
                // not listed on the classpath; no separate vanilla jar to record.
                "vanillaMinecraftJar", "")));

        Files.write(getClasspathFile().get().getAsFile().toPath(), classpath);

        getLogger().lifecycle(
                "Allay: parsed server launch argfile ({} classpath entries, mainClass={})",
                classpath.size(), mainClass);
    }

    private static String absolutize(Path installDir, String entry) {
        Path p = Path.of(entry);
        return (p.isAbsolute() ? p : installDir.resolve(p)).normalize().toString();
    }

    // The argfile carries -DlibraryDirectory=libraries relative to the install
    // dir; the run task's working dir differs, so make it absolute.
    private static String rewriteRelativeProperty(Path installDir, String arg) {
        String prefix = "-DlibraryDirectory=";
        if (arg.startsWith(prefix)) {
            return prefix + absolutize(installDir, arg.substring(prefix.length()));
        }
        return arg;
    }
}
