package me.roundaround.allay.publish.description;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Workflow 3 description-source pipeline (SPEC §5.14, workflow 3, steps
 * 2 + 3). Pure string in / pure string out. Composed of three passes:
 *
 * <ol>
 *   <li><strong>Trim markers.</strong> If any
 *       {@code <!-- modpage:only -->} ... {@code <!-- /modpage:only -->}
 *       pair appears, the output is the concatenation of just those
 *       blocks (whitelist semantics — the rest of the file is dropped).
 *       Otherwise, the file passes through with
 *       {@code <!-- modpage:hide -->} ... {@code <!-- /modpage:hide -->}
 *       blocks stripped (blacklist semantics). The marker comments
 *       themselves are removed in either case.</li>
 *   <li><strong>Token expansion.</strong> {@code ${MOD_ID}}, {@code ${MOD_NAME}},
 *       {@code ${VERSION}}, {@code ${MINECRAFT_VERSION}}, {@code ${FULL_VERSION}},
 *       {@code ${GROUP_ID}} are replaced from the supplied bindings.
 *       Unrecognized tokens are left in place verbatim.</li>
 * </ol>
 *
 * <p>A single source markdown file can therefore serve both GitHub
 * (where it's the README) and the mod page (where Allay strips the
 * dev-only sections).
 */
public final class DescriptionRenderer {

    private static final Pattern HIDE_BLOCK =
            Pattern.compile("<!--\\s*modpage:hide\\s*-->[\\s\\S]*?<!--\\s*/modpage:hide\\s*-->");

    private static final Pattern ONLY_BLOCK =
            Pattern.compile("<!--\\s*modpage:only\\s*-->([\\s\\S]*?)<!--\\s*/modpage:only\\s*-->");

    private static final Pattern TOKEN =
            Pattern.compile("\\$\\{([A-Z_][A-Z0-9_]*)\\}");

    private DescriptionRenderer() {
    }

    /**
     * Apply the trim-markers + token-expansion pipeline.
     *
     * @param source   Raw description content (markdown). May be empty.
     * @param bindings Token → value map. Use the constants in
     *                 {@link #buildBindings} for the canonical set.
     * @return Rendered content ready to upload to a platform.
     */
    public static String render(String source, Map<String, String> bindings) {
        if (source == null || source.isEmpty()) return "";

        String trimmed = applyTrimMarkers(source);
        return expandTokens(trimmed, bindings);
    }

    /**
     * Convenience: build the standard binding map from the project's
     * properties. Mirrors the SPEC §5.14 list.
     */
    public static Map<String, String> buildBindings(
            String groupId,
            String modId,
            String modName,
            String version,
            String minecraftVersion,
            String fullVersion) {
        return Map.of(
                "GROUP_ID", groupId,
                "MOD_ID", modId,
                "MOD_NAME", modName,
                "VERSION", version,
                "MINECRAFT_VERSION", minecraftVersion,
                "FULL_VERSION", fullVersion);
    }

    private static String applyTrimMarkers(String source) {
        Matcher onlyMatcher = ONLY_BLOCK.matcher(source);
        if (onlyMatcher.find()) {
            // Whitelist semantics: collect every modpage:only block's body
            // and concatenate. The first-match check above is just to skip
            // the regex walk when no markers exist.
            StringBuilder kept = new StringBuilder();
            onlyMatcher.reset();
            while (onlyMatcher.find()) {
                if (kept.length() > 0) {
                    kept.append("\n");
                }
                kept.append(onlyMatcher.group(1).strip());
            }
            return kept.toString();
        }
        // No whitelist markers — strip every blacklist block.
        return HIDE_BLOCK.matcher(source).replaceAll("");
    }

    static String expandTokens(String value, Map<String, String> bindings) {
        if (value == null || value.indexOf('$') < 0) return value;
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
