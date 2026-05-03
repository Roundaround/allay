package me.roundaround.allay.variants;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlFormat;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

/**
 * Variant manifest updater for TOML manifests
 * ({@code META-INF/neoforge.mods.toml} / {@code META-INF/mods.toml}).
 * Edits {@code [[mods]][0].displayName} and {@code [[mods]][0].description}
 * per SPEC §5.10. Subsequent {@code [[mods]]} entries (rare — most mods
 * declare one) are left untouched, matching the pattern Allay's main
 * manifest patcher uses.
 */
public final class TomlVariantManifestUpdater implements VariantManifestUpdater {

    @Override
    public String update(String sourceContent, String variantName) {
        if (sourceContent == null || sourceContent.isBlank()) {
            return sourceContent;
        }
        CommentedConfig config = TomlFormat.instance().createParser()
                .parse(new StringReader(sourceContent));
        List<Config> mods = config.get("mods");
        if (mods == null || mods.isEmpty()) {
            return sourceContent;
        }
        Config modsEntry = mods.get(0);

        String existingName = modsEntry.getOrElse("displayName", "");
        modsEntry.set("displayName", existingName + " (" + variantName + ")");

        String existingDescription = modsEntry.getOrElse("description", "");
        modsEntry.set("description",
                VariantDescriptionInjector.inject(existingDescription, variantName));

        StringWriter sw = new StringWriter();
        TomlFormat.instance().createWriter().write(config, sw);
        return sw.toString();
    }
}
