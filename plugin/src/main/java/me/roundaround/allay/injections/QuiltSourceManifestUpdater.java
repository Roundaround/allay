package me.roundaround.allay.injections;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Source-manifest updater for Quilt's {@code quilt.mod.json}
 * (SPEC §5.13). Writes resolved injected-interface entries into
 * {@code quilt_loader.injected_interfaces}, with class names slashed
 * (loader convention; matches Fabric / Loom) and target keys sorted
 * alphabetically.
 *
 * <p>Behaves analogously to {@link FabricSourceManifestUpdater} — the only
 * structural difference is parent: Fabric nests under
 * {@code custom["loom:injected_interfaces"]}; Quilt nests directly under
 * {@code quilt_loader.injected_interfaces}.
 *
 * <p>Empty-removal semantic: when {@code injections} is empty, any
 * existing {@code injected_interfaces} entry is removed (and an empty
 * {@code quilt_loader} object is dropped along with it). Keeps the
 * source manifest in sync with what the build actually produces.
 */
public final class QuiltSourceManifestUpdater implements SourceManifestUpdater {

    private static final String INJECTED_INTERFACES_KEY = "injected_interfaces";

    @Override
    public UpdateResult update(String sourceContent, TreeMap<String, TreeSet<String>> injections) {
        JsonObject manifest;
        if (sourceContent == null || sourceContent.isBlank()) {
            manifest = new JsonObject();
        } else {
            JsonElement parsed = JsonParser.parseString(sourceContent);
            manifest = parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
        }

        JsonObject quiltLoader = manifest.has("quilt_loader") && manifest.get("quilt_loader").isJsonObject()
                ? manifest.getAsJsonObject("quilt_loader")
                : new JsonObject();

        if (injections.isEmpty()) {
            if (!quiltLoader.has(INJECTED_INTERFACES_KEY)) {
                return UpdateResult.inlineOnly(sourceContent);
            }
            quiltLoader.remove(INJECTED_INTERFACES_KEY);
            if (quiltLoader.isEmpty()) {
                manifest.remove("quilt_loader");
            } else {
                manifest.add("quilt_loader", quiltLoader);
            }
            return UpdateResult.inlineOnly(render(manifest));
        }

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
        quiltLoader.add(INJECTED_INTERFACES_KEY, section);
        manifest.add("quilt_loader", quiltLoader);
        return UpdateResult.inlineOnly(render(manifest));
    }

    private static String render(JsonObject manifest) {
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(manifest);
    }
}
