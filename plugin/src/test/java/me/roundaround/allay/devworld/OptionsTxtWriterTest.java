package me.roundaround.allay.devworld;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OptionsTxtWriterTest {

    private static final OptionsTxtWriter.KnownDefaults DEFAULTS =
            new OptionsTxtWriter.KnownDefaults(1920, 1080, 0.69, 0.0, 0);

    @Test
    void emptyInputProducesAllKnownKeysInCanonicalOrder() {
        List<String> result = OptionsTxtWriter.rewrite(List.of(), DEFAULTS);

        assertEquals(List.of(
                "overrideWidth:1920",
                "overrideHeight:1080",
                "soundCategory_master:0.69",
                "soundCategory_music:0.0",
                "narrator:0"
        ), result);
    }

    @Test
    void rewritesKnownKeyValuesWhenAlreadyPresent() {
        List<String> existing = List.of(
                "overrideWidth:800",
                "overrideHeight:600",
                "soundCategory_master:1.0",
                "soundCategory_music:1.0",
                "narrator:1"
        );

        List<String> result = OptionsTxtWriter.rewrite(existing, DEFAULTS);

        assertEquals(List.of(
                "overrideWidth:1920",
                "overrideHeight:1080",
                "soundCategory_master:0.69",
                "soundCategory_music:0.0",
                "narrator:0"
        ), result, "Existing known-key values rewritten to configured defaults");
    }

    @Test
    void preservesUnknownKeysVerbatim() {
        List<String> existing = List.of(
                "lang:en_us",
                "fov:0.5",
                "guiScale:2"
        );

        List<String> result = OptionsTxtWriter.rewrite(existing, DEFAULTS);

        assertEquals(List.of(
                "lang:en_us",
                "fov:0.5",
                "guiScale:2",
                "overrideWidth:1920",
                "overrideHeight:1080",
                "soundCategory_master:0.69",
                "soundCategory_music:0.0",
                "narrator:0"
        ), result, "Unknown keys preserved + missing known keys appended at the end");
    }

    @Test
    void rewriteInPlacePreservesLineOrder() {
        // Known and unknown keys interleaved. Known-key values get rewritten in
        // their existing positions; unknown keys are kept where they were.
        List<String> existing = List.of(
                "lang:en_us",
                "overrideHeight:600",
                "fov:0.5",
                "overrideWidth:800",
                "guiScale:2",
                "soundCategory_master:1.0",
                "soundCategory_music:1.0",
                "narrator:2"
        );

        List<String> result = OptionsTxtWriter.rewrite(existing, DEFAULTS);

        assertEquals(List.of(
                "lang:en_us",
                "overrideHeight:1080",
                "fov:0.5",
                "overrideWidth:1920",
                "guiScale:2",
                "soundCategory_master:0.69",
                "soundCategory_music:0.0",
                "narrator:0"
        ), result, "In-place rewrite preserves key order; no appended known keys when all already present");
    }

    @Test
    void appendsOnlyMissingKnownKeys() {
        // Some known keys present, others not. Append only the missing ones.
        List<String> existing = List.of(
                "lang:en_us",
                "overrideWidth:800"
        );

        List<String> result = OptionsTxtWriter.rewrite(existing, DEFAULTS);

        assertEquals(List.of(
                "lang:en_us",
                "overrideWidth:1920",
                "overrideHeight:1080",
                "soundCategory_master:0.69",
                "soundCategory_music:0.0",
                "narrator:0"
        ), result);
    }

    @Test
    void preservesCommentLinesVerbatim() {
        List<String> existing = List.of(
                "# Hand-tuned options",
                "overrideWidth:800",
                "# end of width section"
        );

        List<String> result = OptionsTxtWriter.rewrite(existing, DEFAULTS);

        assertEquals(List.of(
                "# Hand-tuned options",
                "overrideWidth:1920",
                "# end of width section",
                "overrideHeight:1080",
                "soundCategory_master:0.69",
                "soundCategory_music:0.0",
                "narrator:0"
        ), result, "Comment lines (# prefix) and ordering preserved");
    }

    @Test
    void narratorEnumValuesRoundtrip() {
        // 0=Off, 1=Tells all, 2=Tells chat, 3=Tells system. Default 0 keeps
        // the voice quiet — important for dev work since F11 is the default
        // toggle and getting bumped accidentally is jarring.
        for (int v : new int[]{0, 1, 2, 3}) {
            OptionsTxtWriter.KnownDefaults d =
                    new OptionsTxtWriter.KnownDefaults(1920, 1080, 0.5, 0.5, v);
            List<String> result = OptionsTxtWriter.rewrite(List.of(), d);
            assertEquals("narrator:" + v, result.get(4),
                    "narrator value " + v + " formatted as integer");
        }
    }

    @Test
    void preservesValuesContainingColons() {
        // Some Minecraft options use colons in their values (e.g. key bindings).
        // The split must only consume the FIRST colon.
        List<String> existing = List.of(
                "key_key.attack:key.mouse.left:0:0"
        );

        List<String> result = OptionsTxtWriter.rewrite(existing, DEFAULTS);

        // The first line is preserved verbatim — extracting the key returns
        // "key_key.attack" (not in known set), so the line passes through.
        assertEquals("key_key.attack:key.mouse.left:0:0", result.get(0));
    }

    @Test
    void preservesBlankLinesAndMalformedLinesVerbatim() {
        List<String> existing = List.of(
                "",
                "no-colon-here",
                ":empty-key",
                "trailingcolon:"
        );

        List<String> result = OptionsTxtWriter.rewrite(existing, DEFAULTS);

        // First four lines preserved verbatim (blank, no-colon, empty-key — all
        // skipped by extractKey — and trailingcolon which IS a valid key but not
        // a known one). Then five known keys appended.
        assertEquals(9, result.size());
        assertEquals("", result.get(0));
        assertEquals("no-colon-here", result.get(1));
        assertEquals(":empty-key", result.get(2));
        assertEquals("trailingcolon:", result.get(3));
    }

    @Test
    void honorsConfiguredValuesNotJustDefaults() {
        // Predecessor bug: rewrote known-key values with hardcoded literals
        // instead of the configured ones. This test pins the configured values.
        OptionsTxtWriter.KnownDefaults custom =
                new OptionsTxtWriter.KnownDefaults(2560, 1440, 0.5, 0.25, 3);

        List<String> result = OptionsTxtWriter.rewrite(List.of(), custom);

        assertEquals(List.of(
                "overrideWidth:2560",
                "overrideHeight:1440",
                "soundCategory_master:0.5",
                "soundCategory_music:0.25",
                "narrator:3"
        ), result);
    }

    @Test
    void doubleZeroFormatsAsZeroDotZeroNotZero() {
        // Double.toString(0.0) → "0.0", which matches Minecraft's format.
        // Java's plain Integer.toString-style "0" would diverge.
        OptionsTxtWriter.KnownDefaults zeros =
                new OptionsTxtWriter.KnownDefaults(0, 0, 0.0, 0.0, 0);
        List<String> result = OptionsTxtWriter.rewrite(List.of(), zeros);
        assertEquals("soundCategory_master:0.0", result.get(2));
        assertEquals("soundCategory_music:0.0", result.get(3));
    }
}
