package me.roundaround.allay.runs;

import com.google.gson.Gson;
import me.roundaround.allay.game.VersionMetadata;
import me.roundaround.allay.install.LaunchProfile;
import me.roundaround.allay.install.LaunchProfileManifest;
import org.gradle.process.CommandLineArgumentProvider;

import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Variable substitution for Mojang launch profile arg lists.
 * Replaces {@code ${variable}} placeholders that appear in the profile's
 * {@code arguments.jvm} and {@code arguments.game} arrays with concrete
 * values resolved at task-execution time.
 *
 * <p>Two {@link CommandLineArgumentProvider} factory methods produce
 * Gradle-friendly arg providers for JVM args and game args respectively.
 * Both read the parsed manifest from disk lazily so the configuration-
 * cache entry doesn't capture the manifest contents directly.
 */
public final class LaunchProfileArgs {

    private LaunchProfileArgs() {}

    /**
     * Build the substitution variable map for a given run configuration.
     * Most values are known at config time; {@code assets_index_name}
     * comes from {@link VersionMetadata#assetIndex()} read at task time.
     */
    static Map<String, String> substitutionVars(
            Path installDir,
            String launchProfileId,
            File runDir,
            File nativesDir,
            File assetsDir,
            File versionMetadataFile,
            AuthIdentity auth) {
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("library_directory", installDir.resolve("libraries").toAbsolutePath().toString());
        vars.put("classpath_separator", File.pathSeparator);
        vars.put("version_name", launchProfileId);
        vars.put("game_directory", runDir.getAbsolutePath());
        vars.put("assets_root", assetsDir.getAbsolutePath());
        vars.put("assets_index_name", readAssetIndexId(versionMetadataFile));
        vars.put("natives_directory", nativesDir.getAbsolutePath());
        vars.put("version_type", "release");
        vars.put("user_type", "msa");
        vars.put("clientid", "0");
        // Allay-equivalent of the values Mojang's launcher would
        // populate. Plain literals keep -Dminecraft.launcher.*
        // properties readable in the dev JVM without exposing a real
        // launcher identity.
        vars.put("launcher_name", "Allay");
        vars.put("launcher_version", "dev");
        vars.put("auth_xuid", auth.xuid());
        vars.put("auth_player_name", auth.playerName());
        vars.put("auth_uuid", auth.uuid());
        vars.put("auth_access_token", auth.accessToken());
        // ${classpath} is the only placeholder Gradle's JavaExec
        // populates itself (via its own classpath property). Substituting
        // it here would double-list jars; emit a literal that the JVM
        // collapses to a no-op classpath entry instead.
        vars.put("classpath", "");
        return vars;
    }

    static String substitute(String template, Map<String, String> vars) {
        String out = template;
        for (Map.Entry<String, String> e : vars.entrySet()) {
            out = out.replace("${" + e.getKey() + "}", e.getValue());
        }
        return out;
    }

    private static String readAssetIndexId(File versionMetadataFile) {
        try {
            String json = Files.readString(versionMetadataFile.toPath());
            VersionMetadata meta = new Gson().fromJson(json, VersionMetadata.class);
            return meta.assetIndex().id();
        } catch (IOException e) {
            throw new RuntimeException(
                    "Could not read asset index id from " + versionMetadataFile, e);
        }
    }

    public static CommandLineArgumentProvider jvmArgs(
            Path manifestFile, Path installDir, String launchProfileId,
            File runDir, File nativesDir, File assetsDir, File versionMetadataFile,
            AuthIdentity auth) {
        return new SubstitutedArgsProvider(manifestFile, installDir, launchProfileId,
                runDir, nativesDir, assetsDir, versionMetadataFile, auth,
                /*game*/ false, /*excludeAuthFlags*/ false);
    }

    public static CommandLineArgumentProvider gameArgs(
            Path manifestFile, Path installDir, String launchProfileId,
            File runDir, File nativesDir, File assetsDir, File versionMetadataFile,
            AuthIdentity auth) {
        return new SubstitutedArgsProvider(manifestFile, installDir, launchProfileId,
                runDir, nativesDir, assetsDir, versionMetadataFile, auth,
                /*game*/ true, /*excludeAuthFlags*/ false);
    }

    /**
     * Variant of {@link #gameArgs} that drops the {@code --username} /
     * {@code --uuid} / {@code --accessToken} / {@code --userType} flag
     * pairs from the substituted output. Used by {@code runClientAuthenticated}
     * so the four auth flags come solely from
     * {@link me.roundaround.allay.auth.AuthenticatedRunArgsProvider}; the
     * launch profile would otherwise emit them filled with the
     * placeholder identity and jopt-simple would reject the duplicates
     * ({@code MultipleArgumentsForOptionException}) at MC main().
     */
    public static CommandLineArgumentProvider gameArgsExcludingAuth(
            Path manifestFile, Path installDir, String launchProfileId,
            File runDir, File nativesDir, File assetsDir, File versionMetadataFile,
            AuthIdentity auth) {
        return new SubstitutedArgsProvider(manifestFile, installDir, launchProfileId,
                runDir, nativesDir, assetsDir, versionMetadataFile, auth,
                /*game*/ true, /*excludeAuthFlags*/ true);
    }

    /**
     * JVM args from a server launch manifest (parsed from the loader's
     * {@code --installServer} argfile by {@code ParseServerArgsTask}).
     * Unlike the client launch profile these need no {@code ${...}}
     * substitution — {@code ParseServerArgsTask} already absolutized every
     * path — so they pass through verbatim.
     */
    public static CommandLineArgumentProvider serverJvmArgs(Path manifestFile) {
        return new LiteralArgsProvider(manifestFile, /*game*/ false);
    }

    /** Game/program args from a server launch manifest. See {@link #serverJvmArgs}. */
    public static CommandLineArgumentProvider serverGameArgs(Path manifestFile) {
        return new LiteralArgsProvider(manifestFile, /*game*/ true);
    }

    private static final class LiteralArgsProvider
            implements CommandLineArgumentProvider, Serializable {
        private static final long serialVersionUID = 1L;
        private final String manifestPath;
        private final boolean gameArgs;

        LiteralArgsProvider(Path manifestFile, boolean gameArgs) {
            this.manifestPath = manifestFile.toAbsolutePath().toString();
            this.gameArgs = gameArgs;
        }

        @Override
        public Iterable<String> asArguments() {
            LaunchProfile profile;
            try {
                profile = LaunchProfileManifest.read(Path.of(manifestPath));
            } catch (IOException e) {
                throw new RuntimeException(
                        "Could not read server launch manifest at " + manifestPath, e);
            }
            return gameArgs ? profile.gameArgs() : profile.jvmArgs();
        }
    }

    private static final class SubstitutedArgsProvider
            implements CommandLineArgumentProvider, Serializable {
        private static final long serialVersionUID = 1L;
        /**
         * Flag pairs that {@link AuthenticatedRunArgsProvider} re-emits with
         * the live credentials. When {@code excludeAuthFlags} is set we drop
         * any occurrence here so MC's joptsimple parser doesn't see
         * duplicate {@code --uuid} / etc. (which raises
         * {@code MultipleArgumentsForOptionException}, not a last-wins).
         */
        private static final Set<String> AUTH_FLAGS = Set.of(
                "--username", "--uuid", "--accessToken", "--userType");

        private final String manifestPath;
        private final String installPath;
        private final String launchProfileId;
        private final String runDirPath;
        private final String nativesDirPath;
        private final String assetsDirPath;
        private final String versionMetadataPath;
        private final AuthIdentity auth;
        private final boolean gameArgs;
        private final boolean excludeAuthFlags;

        SubstitutedArgsProvider(
                Path manifestFile, Path installDir, String launchProfileId,
                File runDir, File nativesDir, File assetsDir, File versionMetadataFile,
                AuthIdentity auth, boolean gameArgs, boolean excludeAuthFlags) {
            this.manifestPath = manifestFile.toAbsolutePath().toString();
            this.installPath = installDir.toAbsolutePath().toString();
            this.launchProfileId = launchProfileId;
            this.runDirPath = runDir.getAbsolutePath();
            this.nativesDirPath = nativesDir.getAbsolutePath();
            this.assetsDirPath = assetsDir.getAbsolutePath();
            this.versionMetadataPath = versionMetadataFile.getAbsolutePath();
            this.auth = auth;
            this.gameArgs = gameArgs;
            this.excludeAuthFlags = excludeAuthFlags;
        }

        @Override
        public Iterable<String> asArguments() {
            LaunchProfile profile;
            try {
                profile = LaunchProfileManifest.read(Path.of(manifestPath));
            } catch (IOException e) {
                throw new RuntimeException(
                        "Could not read launch profile manifest at " + manifestPath, e);
            }
            Map<String, String> vars = substitutionVars(
                    Path.of(installPath), launchProfileId,
                    new File(runDirPath), new File(nativesDirPath), new File(assetsDirPath),
                    new File(versionMetadataPath), auth);
            List<String> source = gameArgs ? profile.gameArgs() : profile.jvmArgs();
            List<String> out = new ArrayList<>(source.size());
            for (int i = 0; i < source.size(); i++) {
                String arg = source.get(i);
                // Drop the `-cp ${classpath}` pair on JVM args — Gradle's
                // JavaExec adds its own -cp from the task's classpath
                // property; leaving the launcher's empty placeholder
                // in produces a malformed second -cp that java rejects.
                if (!gameArgs && "-cp".equals(arg) && i + 1 < source.size()) {
                    i++;
                    continue;
                }
                if (excludeAuthFlags && AUTH_FLAGS.contains(arg) && i + 1 < source.size()) {
                    i++;
                    continue;
                }
                out.add(substitute(arg, vars));
            }
            return out;
        }
    }

    /**
     * Mojang auth identity placeholder used to substitute the
     * {@code ${auth_*}} variables. Use {@link #placeholder()} for
     * unauthenticated dev launches; the authenticated path constructs
     * one from {@link me.roundaround.allay.auth.CredentialsStore}.
     */
    public record AuthIdentity(String playerName, String uuid, String accessToken, String xuid)
            implements Serializable {
        public static AuthIdentity placeholder() {
            return new AuthIdentity(
                    "Player",
                    "00000000-0000-0000-0000-000000000000",
                    "0",
                    "0");
        }
    }
}
