package me.roundaround.allay.runs;

import com.google.gson.Gson;
import me.roundaround.allay.game.VersionMetadata;
import org.gradle.api.file.FileCollection;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Token substitution for the userdev run-config templates (SPEC §5.16).
 * Replaces {@code {asset_index}} / {@code {assets_root}} /
 * {@code {source_roots}} / {@code {natives}} / {@code {mc_version}} in
 * arbitrary strings against build-time-resolved values.
 *
 * <p>Used by both the {@code JavaExec} argument providers (substitute at
 * task-execution time so the configuration cache stores only the
 * unresolved templates) and the {@code generateRunConfigs} task
 * (substitute once at its own task-execution time so the IDE files carry
 * resolved literal strings — IDE launchers can't run our token
 * substitution at launch).
 *
 * <p>{@link #readAssetIndexId(File)} reads the version metadata JSON
 * lazily — the asset-index id is not always equal to the MC version
 * (the manifest can point a 26.x version at the 26 asset index, etc.).
 */
public final class RunConfigTokens {

    private static final Pattern TOKEN = Pattern.compile("\\{([a-zA-Z_][a-zA-Z0-9_]*)\\}");

    private RunConfigTokens() {}

    public static String substitute(
            String template,
            FileCollection sourceRoots,
            File assetsDir,
            File nativesDir,
            File versionMetadataFile,
            String minecraftVersion) {
        if (template == null || template.indexOf('{') < 0) {
            return template;
        }
        Matcher m = TOKEN.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String token = m.group(1);
            String replacement = switch (token) {
                case "asset_index" -> readAssetIndexId(versionMetadataFile);
                case "assets_root" -> assetsDir.getAbsolutePath();
                case "source_roots" -> sourceRoots.getFiles().stream()
                        .map(File::getAbsolutePath)
                        .collect(Collectors.joining(File.pathSeparator));
                case "natives" -> nativesDir.getAbsolutePath();
                case "mc_version" -> minecraftVersion;
                default -> m.group();
            };
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    public static String readAssetIndexId(File versionMetadataFile) {
        try {
            String json = Files.readString(versionMetadataFile.toPath());
            VersionMetadata meta = new Gson().fromJson(json, VersionMetadata.class);
            if (meta == null || meta.assetIndex() == null || meta.assetIndex().id() == null) {
                throw new IOException("assetIndex.id missing in " + versionMetadataFile);
            }
            return meta.assetIndex().id();
        } catch (IOException e) {
            throw new RuntimeException(
                    "Could not read assetIndex.id from version metadata at " + versionMetadataFile
                            + " — has fetchVersionMetadata run? "
                            + "(:runClient and :generateRunConfigs depend on fetchAssets which depends on"
                            + " fetchAssetIndex which depends on fetchVersionMetadata; the file"
                            + " should exist by now.)",
                    e);
        }
    }

    public static boolean containsToken(String s) {
        return s != null && s.indexOf('{') >= 0 && s.indexOf('}') > s.indexOf('{');
    }
}
