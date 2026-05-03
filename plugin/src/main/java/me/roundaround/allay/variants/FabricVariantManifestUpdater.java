package me.roundaround.allay.variants;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Variant manifest updater for Fabric/Quilt-style JSON manifests
 * ({@code fabric.mod.json} / {@code quilt.mod.json}). Edits the root
 * {@code name} and {@code description} fields per SPEC §5.10.
 */
public final class FabricVariantManifestUpdater implements VariantManifestUpdater {

    @Override
    public String update(String sourceContent, String variantName) {
        if (sourceContent == null || sourceContent.isBlank()) {
            return sourceContent;
        }
        JsonElement parsed = JsonParser.parseString(sourceContent);
        if (!parsed.isJsonObject()) {
            return sourceContent;
        }
        JsonObject root = parsed.getAsJsonObject();

        String existingName = root.has("name") && root.get("name").isJsonPrimitive()
                ? root.get("name").getAsString()
                : "";
        root.addProperty("name", existingName + " (" + variantName + ")");

        String existingDescription = root.has("description") && root.get("description").isJsonPrimitive()
                ? root.get("description").getAsString()
                : "";
        root.addProperty("description",
                VariantDescriptionInjector.inject(existingDescription, variantName));

        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
    }
}
