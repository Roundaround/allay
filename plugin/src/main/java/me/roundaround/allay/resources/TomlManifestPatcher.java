package me.roundaround.allay.resources;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlFormat;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manifest patcher for the TOML-based loaders — NeoForge
 * ({@code META-INF/neoforge.mods.toml}) and Forge ({@code META-INF/mods.toml}).
 * Both share the same schema for the fields Allay touches at 26.1+, so a
 * single class parameterized by {@link #loaderDependencyId} handles both;
 * if the schemas diverge later this can split into two classes behind the
 * {@link ManifestPatcher} interface without disturbing the dispatch in
 * {@link PopulateModResourcesTask}.
 *
 * <p>What's patched (per SPEC §5.5 step 2):
 * <ul>
 *   <li>Top-level {@code modLoader} (default {@code "javafml"}) and
 *       {@code loaderVersion} ({@code [{loader_version},)} range) when missing.</li>
 *   <li>{@code [[mods]]} table: ensures one entry exists; fills missing
 *       {@code modId}, {@code version}, {@code displayName}, {@code logoFile}
 *       defaults via {@code ${modId}} / {@code ${version}} tokens.</li>
 *   <li>Description footer ({@code Built with Allay v{version}.}) appended
 *       to the [[mods]] entry's description if not already present.</li>
 *   <li>{@code [[mixins]] config = "..."} entries — one per discovered mixin
 *       config filename, sorted, deduped against existing entries.</li>
 *   <li>{@code [[dependencies.{modId}]]} entries for the active loader
 *       (NeoForge / Forge) and Minecraft, both with
 *       {@code versionRange = "[X,)"} and {@code type = "required"} when
 *       the dep isn't already declared.</li>
 *   <li>Final {@code ${modId}} / {@code ${version}} token expansion over
 *       the rendered TOML string.</li>
 * </ul>
 *
 * <p>What's <strong>not</strong> patched (intentional gaps):
 * <ul>
 *   <li>Allay's {@code @Entrypoint} annotation has no NeoForge/Forge analog
 *       in the manifest — those loaders use {@code @Mod}-annotated classes
 *       discovered by FML at runtime. Allay's entrypoint scan output is
 *       skipped here; consumer code on NeoForge/Forge is expected to
 *       carry its own {@code @Mod} class.</li>
 *   <li>Injected interfaces — NeoForge has its own table key for this and
 *       Forge's at-26.1+ mechanism is TBD. Skipped until a real consumer
 *       is wired through (SPEC §5.13).</li>
 * </ul>
 */
public final class TomlManifestPatcher implements ManifestPatcher {

    private static final Pattern TOKEN = Pattern.compile("\\$\\{([a-zA-Z_][a-zA-Z0-9_]*)\\}");

    private final String loaderDependencyId;

    public TomlManifestPatcher(String loaderDependencyId) {
        this.loaderDependencyId = loaderDependencyId;
    }

    @Override
    public String patch(String sourceContent, PatchContext context) {
        CommentedConfig config = parseOrEmpty(sourceContent);

        applyTopLevelDefaults(config, context);
        Config modsEntry = ensureModsEntry(config);
        applyModsEntryDefaults(modsEntry);
        appendDescriptionFooter(modsEntry, context);
        addMixinConfigs(config, context);
        addDependencies(config, context);

        String rendered = render(config);
        return expandTokens(rendered, Map.of(
                "modId", context.modId(),
                "version", context.fullVersion()
        ));
    }

    private static CommentedConfig parseOrEmpty(String sourceContent) {
        if (sourceContent == null || sourceContent.isBlank()) {
            return TomlFormat.newConfig();
        }
        return TomlFormat.instance().createParser().parse(new StringReader(sourceContent));
    }

    private void applyTopLevelDefaults(CommentedConfig config, PatchContext context) {
        if (!config.contains("modLoader")) {
            config.set("modLoader", "javafml");
        }
        if (!config.contains("loaderVersion")) {
            config.set("loaderVersion", "[" + context.loaderVersion() + ",)");
        }
    }

    /**
     * Ensures {@code [[mods]]} has at least one entry and returns the
     * first one (Allay only patches the first entry; consumers with
     * multi-mod manifests get their later entries left untouched).
     */
    private static Config ensureModsEntry(CommentedConfig config) {
        List<Config> mods = config.get("mods");
        if (mods == null) {
            mods = new ArrayList<>();
        }
        if (mods.isEmpty()) {
            mods.add(TomlFormat.newConfig());
        }
        config.set("mods", mods);
        return mods.get(0);
    }

    private static void applyModsEntryDefaults(Config modsEntry) {
        if (!modsEntry.contains("modId")) {
            modsEntry.set("modId", "${modId}");
        }
        if (!modsEntry.contains("version")) {
            modsEntry.set("version", "${version}");
        }
        if (!modsEntry.contains("displayName")) {
            modsEntry.set("displayName", "${modId}");
        }
        if (!modsEntry.contains("logoFile")) {
            modsEntry.set("logoFile", "icon.png");
        }
    }

    private static void appendDescriptionFooter(Config modsEntry, PatchContext context) {
        String footer = "Built with Allay v" + context.allayVersion() + ".";
        String existing = modsEntry.getOrElse("description", "");
        if (existing.contains(footer)) {
            return;
        }
        String updated = existing.isEmpty() ? footer : existing + " " + footer;
        modsEntry.set("description", updated);
    }

    private static void addMixinConfigs(CommentedConfig config, PatchContext context) {
        List<Config> existing = config.getOrElse("mixins", new ArrayList<>());
        // TreeSet collects + sorts + dedupes the union of existing entries' "config" fields
        // and the freshly-discovered filenames.
        Set<String> all = new TreeSet<>();
        for (Config entry : existing) {
            String name = entry.get("config");
            if (name != null) {
                all.add(name);
            }
        }
        if (context.mixinConfigFilenames() != null) {
            all.addAll(context.mixinConfigFilenames());
        }
        if (all.isEmpty()) {
            return;
        }
        List<Config> rebuilt = new ArrayList<>();
        for (String filename : all) {
            Config entry = TomlFormat.newConfig();
            entry.set("config", filename);
            rebuilt.add(entry);
        }
        config.set("mixins", rebuilt);
    }

    private void addDependencies(CommentedConfig config, PatchContext context) {
        // TOML path: dependencies.{modId}. We use the multi-element path API to avoid
        // the dot-string parser splitting on dots inside a modId (rare, but possible).
        List<String> depPath = List.of("dependencies", context.modId());
        List<Config> deps = config.getOrElse(depPath, new ArrayList<>());

        Set<String> existingDepIds = new LinkedHashSet<>();
        for (Config dep : deps) {
            String id = dep.get("modId");
            if (id != null) {
                existingDepIds.add(id);
            }
        }

        if (!existingDepIds.contains(loaderDependencyId)) {
            deps.add(buildDependency(loaderDependencyId, "[" + context.loaderVersion() + ",)"));
        }
        if (!existingDepIds.contains("minecraft")) {
            deps.add(buildDependency("minecraft", "[" + context.minecraftVersion() + ",)"));
        }
        config.set(depPath, deps);
    }

    private static Config buildDependency(String modId, String versionRange) {
        Config dep = TomlFormat.newConfig();
        dep.set("modId", modId);
        dep.set("type", "required");
        dep.set("versionRange", versionRange);
        dep.set("ordering", "NONE");
        dep.set("side", "BOTH");
        return dep;
    }

    private static String render(Config config) {
        StringWriter sw = new StringWriter();
        TomlFormat.instance().createWriter().write(config, sw);
        return sw.toString();
    }

    static String expandTokens(String value, Map<String, String> bindings) {
        if (value == null || value.indexOf('$') < 0) {
            return value;
        }
        Matcher m = TOKEN.matcher(value);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String key = m.group(1);
            String replacement = bindings.containsKey(key) ? bindings.get(key) : m.group();
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }
}
