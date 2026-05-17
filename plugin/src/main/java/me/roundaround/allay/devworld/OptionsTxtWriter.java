package me.roundaround.allay.devworld;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure rewriter for Minecraft's {@code options.txt} (SPEC §5.11). Knows
 * about exactly five keys — {@code overrideWidth}, {@code overrideHeight},
 * {@code soundCategory_master}, {@code soundCategory_music},
 * {@code narrator} — and rewrites their values to whatever the consumer
 * configured. Every other line in the file is preserved verbatim.
 *
 * <p>If an existing file already contains one of the known keys, that
 * line's value gets replaced. If a known key is absent, it gets appended
 * at the end (in the canonical order above) so the resulting file always
 * reflects the configured values regardless of the input shape.
 *
 * <p>The {@code KnownDefaults} record collects the four configurable
 * values; the {@code rewrite} method takes the original lines (or none,
 * for a fresh-init) and the defaults, and returns the new line set.
 *
 * <p>Pure string in / pure string out — no I/O, so the unit test suite
 * can exercise every edge case without filesystem fixtures.
 */
public final class OptionsTxtWriter {

    /**
     * Canonical order of the four keys Allay manages. Used as the append
     * order when the keys aren't already present.
     */
    private static final List<String> KNOWN_KEYS = List.of(
            "overrideWidth",
            "overrideHeight",
            "soundCategory_master",
            "soundCategory_music",
            "narrator"
    );

    private OptionsTxtWriter() {
    }

    /**
     * Configurable values for the five keys this writer manages. Width
     * and height are integer pixel counts; sound values are floats
     * between 0.0 and 1.0 (Minecraft's slider range); narrator is
     * Minecraft's integer enum (0=Off, 1=Tells all, 2=Tells chat,
     * 3=Tells system). Default narrator value is {@code 0} so a stray
     * F11 in development doesn't bring up the voice — useful as a
     * dev-world ergonomic.
     */
    public record KnownDefaults(int width, int height, double soundMaster, double soundMusic,
                                int narrator) {
        String formattedValue(String key) {
            return switch (key) {
                case "overrideWidth" -> Integer.toString(width);
                case "overrideHeight" -> Integer.toString(height);
                case "soundCategory_master" -> formatDouble(soundMaster);
                case "soundCategory_music" -> formatDouble(soundMusic);
                case "narrator" -> Integer.toString(narrator);
                default -> throw new IllegalArgumentException(
                        "OptionsTxtWriter only knows about " + KNOWN_KEYS + ", got: " + key);
            };
        }

        private static String formatDouble(double value) {
            // Minecraft's options.txt uses plain decimal notation. Java's default
            // Double.toString produces e.g. "0.0" for 0.0 and "0.69" for 0.69 —
            // both already match the format Minecraft writes itself.
            return Double.toString(value);
        }
    }

    /**
     * Build the new line set for {@code options.txt}.
     *
     * @param existingLines Lines from the existing file, in order. Empty
     *                      list when initializing fresh.
     * @param defaults      Configured values for the four known keys.
     * @return New line set: every existing line preserved (with known-key
     *         values rewritten in place), and any missing known keys
     *         appended at the end in canonical order.
     */
    public static List<String> rewrite(List<String> existingLines, KnownDefaults defaults) {
        // Track which known keys we've already seen in the existing input so
        // missing ones can be appended at the end. LinkedHashMap so iteration
        // matches insertion order; we use it as an ordered set.
        Map<String, Boolean> seenKnownKeys = new LinkedHashMap<>();
        for (String key : KNOWN_KEYS) {
            seenKnownKeys.put(key, false);
        }

        List<String> result = new ArrayList<>(existingLines.size() + KNOWN_KEYS.size());
        for (String line : existingLines) {
            String key = extractKey(line);
            if (key != null && seenKnownKeys.containsKey(key)) {
                result.add(key + ":" + defaults.formattedValue(key));
                seenKnownKeys.put(key, true);
            } else {
                // Unknown key, malformed line, comment, or blank — preserve verbatim.
                result.add(line);
            }
        }
        for (String key : KNOWN_KEYS) {
            if (!seenKnownKeys.get(key)) {
                result.add(key + ":" + defaults.formattedValue(key));
            }
        }
        return result;
    }

    /**
     * Extract the key portion of an {@code options.txt} line. Returns
     * {@code null} for lines without a colon, comment lines (starting with
     * {@code #}), or blank lines — those are preserved verbatim.
     *
     * <p>Lines like {@code key:value:with:more:colons} are common (some
     * Minecraft options encode colons in their values), so we split only
     * on the FIRST colon.
     */
    private static String extractKey(String line) {
        if (line == null || line.isBlank() || line.startsWith("#")) {
            return null;
        }
        int colon = line.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        return line.substring(0, colon);
    }
}
