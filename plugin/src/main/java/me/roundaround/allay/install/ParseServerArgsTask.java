package me.roundaround.allay.install;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import java.util.stream.Stream;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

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
 *
 * <p>Forge instead launches a bootstrap-shim jar ({@code -jar
 * forge-<ver>-shim.jar}); since the shim resolves its library list relative
 * to the working dir (which differs from ours), this task reads the shim's
 * embedded recipe ({@code bootstrap-shim.properties} + {@code
 * bootstrap-shim.list}) and builds the absolute classpath + real main class
 * directly, so the run can keep its working dir at {@code run/}. There the
 * client-stripped {@code forge-<ver>-server.jar} IS on the classpath.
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

    @OutputFile
    public abstract RegularFileProperty getManifestFile();

    @OutputFile
    public abstract RegularFileProperty getClasspathFile();

    @TaskAction
    public void parse() throws IOException {
        Path installDir = getInstallDirectory().get().getAsFile().toPath().toAbsolutePath();
        Path argfile = findUnixArgsFile(installDir);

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
            } else if (t.equals("-jar") && i + 1 < tokens.length) {
                // Forge launches a bootstrap-shim jar (java -jar forge-<ver>-shim.jar)
                // instead of -classpath. The shim resolves its library list relative
                // to the CWD — which for our run is the consumer run/, not the install
                // dir — so rather than run the shim we read its embedded recipe
                // (bootstrap-shim.properties + bootstrap-shim.list) and build the
                // absolute classpath + real main class ourselves, exactly as the
                // -classpath path does. The run task then keeps its working dir at
                // run/ (where mods + world live) while libraries resolve against the
                // install dir. The recipe's classpath already includes the
                // client-stripped forge-<ver>-server.jar.
                ShimRecipe recipe = readForgeShim(installDir,
                        Path.of(absolutize(installDir, tokens[i + 1])));
                mainClass = recipe.mainClass();
                classpath.addAll(recipe.classpath());
                gameArgs.addAll(recipe.arguments());
                for (int j = i + 2; j < tokens.length; j++) {
                    gameArgs.add(tokens[j]);
                }
                break;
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

    // Locate the loader's single launch argfile by name rather than a hardcoded
    // version-keyed path — the installer names its dir after the full artifact
    // version (e.g. Forge's 26.1.2-64.0.8), which doesn't always match the
    // consumer's configured (mcVersion, loaderVersion) pair. There is exactly
    // one unix_args.txt per server install.
    private static Path findUnixArgsFile(Path installDir) throws IOException {
        Path librariesDir = installDir.resolve("libraries");
        if (!Files.isDirectory(librariesDir)) {
            throw new IOException("Allay: server install has no libraries/ under " + installDir
                    + " — did --installServer run?");
        }
        try (Stream<Path> stream = Files.walk(librariesDir)) {
            List<Path> matches = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().equals("unix_args.txt"))
                    .toList();
            if (matches.isEmpty()) {
                throw new IOException("Allay: no unix_args.txt under " + librariesDir
                        + " — the loader's --installServer produced no launch argfile.");
            }
            if (matches.size() > 1) {
                throw new IOException("Allay: multiple unix_args.txt under " + librariesDir
                        + ": " + matches + " — ambiguous server launch argfile.");
            }
            return matches.get(0);
        }
    }

    private record ShimRecipe(String mainClass, List<String> classpath, List<String> arguments) {}

    /**
     * Read a Forge bootstrap-shim jar's embedded launch recipe:
     * {@code bootstrap-shim.properties} ({@code Main-Class} + {@code Arguments},
     * e.g. {@code --launchTarget forge_server}) and {@code bootstrap-shim.list}
     * (one library per line, tab-separated {@code sha\tgav\trelpath}, resolved
     * under the install's {@code libraries/}).
     */
    private static ShimRecipe readForgeShim(Path installDir, Path shimJar) throws IOException {
        Path librariesDir = installDir.resolve("libraries");
        try (ZipFile zip = new ZipFile(shimJar.toFile())) {
            ZipEntry propsEntry = zip.getEntry("bootstrap-shim.properties");
            if (propsEntry == null) {
                throw new IOException("Forge shim jar " + shimJar + " has no bootstrap-shim.properties");
            }
            Properties props = new Properties();
            try (InputStream in = zip.getInputStream(propsEntry)) {
                props.load(in);
            }
            String mainClass = props.getProperty("Main-Class");
            if (mainClass == null || mainClass.isBlank()) {
                throw new IOException("Forge shim bootstrap-shim.properties has no Main-Class");
            }
            List<String> arguments = new ArrayList<>();
            String argLine = props.getProperty("Arguments", "").trim();
            if (!argLine.isEmpty()) {
                for (String a : argLine.split("\\s+")) {
                    arguments.add(a);
                }
            }

            ZipEntry listEntry = zip.getEntry("bootstrap-shim.list");
            if (listEntry == null) {
                throw new IOException("Forge shim jar " + shimJar + " has no bootstrap-shim.list");
            }
            List<String> classpath = new ArrayList<>();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(zip.getInputStream(listEntry), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) {
                        continue;
                    }
                    // sha \t gav \t relative-path-under-libraries
                    String[] cols = line.split("\t");
                    String rel = cols[cols.length - 1].trim();
                    classpath.add(librariesDir.resolve(rel).normalize().toString());
                }
            }
            return new ShimRecipe(mainClass, classpath, arguments);
        }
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
