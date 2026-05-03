package me.roundaround.allay.variants;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlFormat;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TomlVariantManifestUpdaterTest {

    private final TomlVariantManifestUpdater updater = new TomlVariantManifestUpdater();

    @Test
    void appendsVariantSuffixToDisplayNameAndInjectsBeforeFooter() {
        String source = """
                modLoader = "javafml"
                loaderVersion = "[1,)"

                [[mods]]
                modId = "testmod"
                version = "0.1.0+26.1"
                displayName = "Test Mod"
                description = "Original. Built with Allay v0.1.0-SNAPSHOT."
                """;
        String result = updater.update(source, "ALPHA");
        Config parsed = parseToml(result);
        Config modEntry = ((List<Config>) parsed.get("mods")).get(0);

        assertEquals("Test Mod (ALPHA)", modEntry.get("displayName"));
        assertEquals("Original. Mod variant: ALPHA. Built with Allay v0.1.0-SNAPSHOT.",
                modEntry.get("description"));
        // Other fields untouched.
        assertEquals("testmod", modEntry.get("modId"));
        assertEquals("javafml", parsed.get("modLoader"));
    }

    @Test
    void manifestWithoutModsTableLeftAlone() {
        // No [[mods]] section — nothing for the updater to edit. The output should be
        // semantically equivalent to the input even if the byte representation differs.
        String source = """
                modLoader = "javafml"
                """;
        String result = updater.update(source, "ALPHA");
        Config parsed = parseToml(result);
        assertEquals("javafml", parsed.get("modLoader"));
    }

    @Test
    void blankSourceReturnedUnchanged() {
        assertEquals("", updater.update("", "ALPHA"));
    }

    private static Config parseToml(String content) {
        return TomlFormat.instance().createParser().parse(new StringReader(content));
    }
}
