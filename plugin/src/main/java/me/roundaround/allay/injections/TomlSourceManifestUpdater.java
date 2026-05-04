package me.roundaround.allay.injections;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Source-manifest updater for the TOML-based loaders, NeoForge
 * ({@code META-INF/neoforge.mods.toml}) and Forge ({@code META-INF/mods.toml}).
 * Both loaders express interface injection by setting an
 * {@code interfaceInjections = "<path>"} key on the {@code [[mods]]}
 * entry that points at a JSON file shipped alongside the manifest. The
 * JSON has the same shape Loom uses on Fabric:
 * {@code {"target/Class": ["my/Interface"]}}.
 *
 * <p>This updater therefore produces TWO outputs per non-empty resolve:
 * the rewritten manifest (with the {@code interfaceInjections} key
 * pointing at the conventional {@code META-INF/interface_injections.json})
 * and a sidecar {@link SourceManifestUpdater.SidecarFile} containing the
 * JSON content. Empty-resolve removes the manifest key AND requests
 * deletion of the sidecar so the source-of-truth in source matches what
 * the build will produce.
 *
 * <p>The sidecar path is the standard NeoForge convention; consumers
 * who already chose a different filename get the path rewritten to the
 * convention on next run. That's a recoverable change: re-running with
 * the same source state produces the same manifest.
 */
public final class TomlSourceManifestUpdater implements SourceManifestUpdater {

    /**
     * Conventional sidecar location for the injection map. NeoForge's
     * recommended layout puts it under {@code META-INF/}; Forge follows
     * the same convention. Consumers can override the key value
     * post-write — re-runs of the task will rewrite to the convention.
     */
    public static final String DEFAULT_SIDECAR_RELATIVE_PATH =
            "META-INF/interface_injections.json";

    private static final String INTERFACE_INJECTIONS_KEY = "interfaceInjections";

    @Override
    public UpdateResult update(String sourceContent, TreeMap<String, TreeSet<String>> injections) {
        CommentedConfig config = parseOrEmpty(sourceContent);
        Config modsEntry = ensureModsEntry(config);

        if (injections.isEmpty()) {
            Object existing = modsEntry.get(INTERFACE_INJECTIONS_KEY);
            if (existing == null) {
                // Nothing to do — manifest unchanged, no sidecar to remove.
                return UpdateResult.inlineOnly(sourceContent);
            }
            modsEntry.remove(INTERFACE_INJECTIONS_KEY);
            String rendered = render(config);
            // Best-effort sidecar deletion — the file may not actually exist
            // (consumer may have edited the key without creating the file),
            // but the task handles delete-of-missing as a no-op.
            String sidecarPath = existing instanceof String s ? s : DEFAULT_SIDECAR_RELATIVE_PATH;
            return new UpdateResult(rendered, List.of(SidecarFile.delete(sidecarPath)));
        }

        // Set the manifest key to the conventional sidecar path. If the
        // consumer had a non-default value, rewrite to the convention —
        // updateInterfaceInjections is the source of truth for this key.
        modsEntry.set(INTERFACE_INJECTIONS_KEY, DEFAULT_SIDECAR_RELATIVE_PATH);

        String json = renderInjectionsJson(injections);
        return new UpdateResult(
                render(config),
                List.of(SidecarFile.write(DEFAULT_SIDECAR_RELATIVE_PATH, json)));
    }

    private static CommentedConfig parseOrEmpty(String sourceContent) {
        if (sourceContent == null || sourceContent.isBlank()) {
            return TomlFormat.newConfig();
        }
        return TomlFormat.instance().createParser().parse(new StringReader(sourceContent));
    }

    /**
     * Ensure a {@code [[mods]]} entry exists and return it. NeoForge
     * requires at least one entry; if the source manifest doesn't have
     * one yet (rare but possible during initial scaffolding), create one.
     * The entry is returned by reference so the caller mutates it in
     * place.
     */
    @SuppressWarnings("unchecked")
    private static Config ensureModsEntry(CommentedConfig config) {
        Object existing = config.get("mods");
        List<Config> mods;
        if (existing instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Config) {
            mods = (List<Config>) list;
        } else {
            mods = new ArrayList<>();
            config.set("mods", mods);
        }
        if (mods.isEmpty()) {
            mods.add(TomlFormat.newConfig());
        }
        return mods.get(0);
    }

    private static String render(CommentedConfig config) {
        StringWriter sw = new StringWriter();
        TomlFormat.instance().createWriter().write(config, sw);
        return sw.toString();
    }

    private static String renderInjectionsJson(TreeMap<String, TreeSet<String>> injections) {
        // Invert: (interface → targets) → (target → interfaces). Both axes
        // use slashed FQNs per the loom/NeoForge convention; both sorted
        // for stable cross-machine output.
        TreeMap<String, TreeSet<String>> targetToInterfaces = new TreeMap<>();
        for (var entry : injections.entrySet()) {
            String iface = entry.getKey().replace('.', '/');
            for (String target : entry.getValue()) {
                String targetSlashed = target.replace('.', '/');
                targetToInterfaces.computeIfAbsent(targetSlashed, k -> new TreeSet<>()).add(iface);
            }
        }

        JsonObject root = new JsonObject();
        for (var entry : targetToInterfaces.entrySet()) {
            JsonArray arr = new JsonArray();
            for (String iface : entry.getValue()) {
                arr.add(iface);
            }
            root.add(entry.getKey(), arr);
        }
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
    }
}
