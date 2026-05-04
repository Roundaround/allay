package me.roundaround.allay.injections;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Source-manifest updater for Fabric's {@code fabric.mod.json}
 * (SPEC §5.13). Writes resolved injected-interface entries into
 * {@code custom["loom:injected_interfaces"]}, with class names slashed
 * (Fabric/Loom convention) and target keys sorted alphabetically.
 *
 * <p>The input map is {@code interface FQN → set of target FQNs}; the
 * manifest layout inverts that (target as key, interface array as value)
 * because Loom's resolver looks up "for this game class, what interfaces
 * should be injected." The inversion happens here, NOT in the resolver,
 * so the resolver stays loader-agnostic.
 *
 * <p>Empty-removal semantic: when {@code injections} is empty, any
 * existing {@code loom:injected_interfaces} entry is removed (and an
 * empty {@code custom} object is dropped along with it). This keeps the
 * source manifest in sync with what the build actually produces.
 */
public final class FabricSourceManifestUpdater implements SourceManifestUpdater {

    private static final String INJECTED_INTERFACES_KEY = "loom:injected_interfaces";

    @Override
    public UpdateResult update(String sourceContent, TreeMap<String, TreeSet<String>> injections) {
        JsonObject manifest;
        if (sourceContent == null || sourceContent.isBlank()) {
            manifest = new JsonObject();
        } else {
            JsonElement parsed = JsonParser.parseString(sourceContent);
            manifest = parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
        }

        JsonObject custom = manifest.has("custom") && manifest.get("custom").isJsonObject()
                ? manifest.getAsJsonObject("custom")
                : new JsonObject();

        if (injections.isEmpty()) {
            if (!custom.has(INJECTED_INTERFACES_KEY)) {
                // Nothing to remove and nothing to add — return verbatim.
                return UpdateResult.inlineOnly(sourceContent);
            }
            custom.remove(INJECTED_INTERFACES_KEY);
            if (custom.isEmpty()) {
                manifest.remove("custom");
            } else {
                manifest.add("custom", custom);
            }
            return UpdateResult.inlineOnly(render(manifest));
        }

        // Invert: (interface → targets) → (target → interfaces).
        // Both axes use slashed FQNs per Loom convention, both sorted.
        TreeMap<String, TreeSet<String>> targetToInterfaces = new TreeMap<>();
        for (var entry : injections.entrySet()) {
            String iface = entry.getKey().replace('.', '/');
            for (String target : entry.getValue()) {
                String targetSlashed = target.replace('.', '/');
                targetToInterfaces.computeIfAbsent(targetSlashed, k -> new TreeSet<>()).add(iface);
            }
        }

        JsonObject section = new JsonObject();
        for (var entry : targetToInterfaces.entrySet()) {
            JsonArray ifaceArr = new JsonArray();
            for (String iface : entry.getValue()) {
                ifaceArr.add(iface);
            }
            section.add(entry.getKey(), ifaceArr);
        }
        custom.add(INJECTED_INTERFACES_KEY, section);
        manifest.add("custom", custom);
        return UpdateResult.inlineOnly(render(manifest));
    }

    private static String render(JsonObject manifest) {
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(manifest);
    }
}
