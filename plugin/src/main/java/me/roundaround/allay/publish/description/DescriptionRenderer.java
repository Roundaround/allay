package me.roundaround.allay.publish.description;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Workflow 3 description-source pipeline. Pure string in / pure string out.
 * Composed of four passes:
 *
 * <ol>
 *   <li><strong>Trim markers.</strong> If any
 *       {@code <!-- modpage:keep -->} ... {@code <!-- /modpage:keep -->}
 *       pair appears, the output is the concatenation of just those
 *       blocks (whitelist semantics — the rest of the file is dropped).
 *       Otherwise, the file passes through with
 *       {@code <!-- modpage:hide -->} ... {@code <!-- /modpage:hide -->}
 *       blocks stripped (blacklist semantics). The marker comments
 *       themselves are removed in either case.</li>
 *   <li><strong>Host scoping.</strong> {@code <!-- modrinth:only -->} /
 *       {@code <!-- curseforge:only -->} blocks survive only when rendering
 *       for that host; {@code <!-- modrinth:hide -->} /
 *       {@code <!-- curseforge:hide -->} blocks survive everywhere except
 *       that host. Unlike {@code modpage:keep} these are per-block, not
 *       whole-file — an {@code :only} block does not discard the rest of the
 *       document.</li>
 *   <li><strong>Flavor downgrade.</strong> CurseForge only — see
 *       {@link #curseForgeFlavor}.</li>
 *   <li><strong>Token expansion.</strong> {@code ${MOD_ID}}, {@code ${MOD_NAME}},
 *       {@code ${VERSION}}, {@code ${MINECRAFT_VERSION}}, {@code ${FULL_VERSION}},
 *       {@code ${GROUP_ID}} are replaced from the supplied bindings.
 *       Unrecognized tokens are left in place verbatim.</li>
 * </ol>
 *
 * <p>A single source markdown file therefore serves GitHub (where it is
 * committed), Modrinth, and CurseForge — authored once, in Modrinth-flavored
 * markdown, with no duplicated prose.
 */
public final class DescriptionRenderer {

    private static final Pattern HIDE_BLOCK =
            Pattern.compile("<!--\\s*modpage:hide\\s*-->[\\s\\S]*?<!--\\s*/modpage:hide\\s*-->");

    private static final Pattern KEEP_BLOCK =
            Pattern.compile("<!--\\s*modpage:keep\\s*-->([\\s\\S]*?)<!--\\s*/modpage:keep\\s*-->");

    private static final Pattern TOKEN =
            Pattern.compile("\\$\\{([A-Z_][A-Z0-9_]*)\\}");

    private static final Pattern DETAILS_BLOCK = Pattern.compile(
            "<details>\\s*<summary>([\\s\\S]*?)</summary>([\\s\\S]*?)</details>");

    private static final Pattern ANCHOR_LINK =
            Pattern.compile("\\[([^\\]]+)]\\(#[^)]*\\)");

    private static final Pattern EXCESS_BLANK_LINES = Pattern.compile("\n{3,}");

    private DescriptionRenderer() {
    }

    /**
     * Apply the full pipeline for one host.
     *
     * @param source   Raw description content (markdown). May be empty.
     * @param host     Platform being rendered for — selects host-scoped
     *                 markers and the flavor downgrade.
     * @param bindings Token → value map. Use {@link #buildBindings} for the
     *                 canonical set.
     * @return Rendered content ready to upload or paste.
     */
    public static String render(String source, DescriptionHost host, Map<String, String> bindings) {
        if (source == null || source.isEmpty()) return "";

        String trimmed = applyHostScopes(applyTrimMarkers(source), host);
        if (host == DescriptionHost.CURSEFORGE) {
            trimmed = curseForgeFlavor(trimmed);
        }
        return tidy(expandTokens(trimmed, bindings));
    }

    /**
     * Convenience: build the standard binding map from the project's
     * properties.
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
        Matcher keepMatcher = KEEP_BLOCK.matcher(source);
        if (keepMatcher.find()) {
            // Whitelist semantics: collect every modpage:keep block's body
            // and concatenate. The first-match check above is just to skip
            // the regex walk when no markers exist.
            StringBuilder kept = new StringBuilder();
            keepMatcher.reset();
            while (keepMatcher.find()) {
                if (kept.length() > 0) {
                    kept.append("\n");
                }
                kept.append(keepMatcher.group(1).strip());
            }
            return kept.toString();
        }
        // No whitelist markers — strip every blacklist block.
        return HIDE_BLOCK.matcher(source).replaceAll("");
    }

    private static String applyHostScopes(String source, DescriptionHost host) {
        String result = source;
        for (DescriptionHost candidate : DescriptionHost.values()) {
            boolean self = candidate == host;
            result = replaceBlock(result, candidate.slug() + ":only", self);
            result = replaceBlock(result, candidate.slug() + ":hide", !self);
        }
        return result;
    }

    /** Unwrap a marker block's body when {@code keepBody}, else drop block and body. */
    private static String replaceBlock(String source, String marker, boolean keepBody) {
        Pattern pattern = Pattern.compile(
                "<!--\\s*" + Pattern.quote(marker) + "\\s*-->([\\s\\S]*?)<!--\\s*/"
                        + Pattern.quote(marker) + "\\s*-->");
        Matcher m = pattern.matcher(source);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(out, Matcher.quoteReplacement(keepBody ? m.group(1).strip() : ""));
        }
        m.appendTail(out);
        return out.toString();
    }

    /**
     * Downgrade Modrinth-flavored markdown to what CurseForge's description
     * editor actually renders. CurseForge strips {@code <details>} outright
     * (a collapsible silently becomes an unlabeled wall of text) and has no
     * heading anchors (an in-page link becomes a dead one), so both are
     * rewritten rather than left to fail quietly on the live page.
     */
    static String curseForgeFlavor(String source) {
        Matcher details = DETAILS_BLOCK.matcher(source);
        StringBuilder out = new StringBuilder();
        while (details.find()) {
            String summary = inlineHtmlToMarkdown(details.group(1));
            String body = details.group(2).strip();
            details.appendReplacement(out,
                    Matcher.quoteReplacement("### " + summary + "\n\n" + body));
        }
        details.appendTail(out);

        return ANCHOR_LINK.matcher(out.toString()).replaceAll(m -> Matcher.quoteReplacement(
                "**" + m.group(1) + "**"));
    }

    /** Reduce a {@code <summary>}'s inline HTML to markdown for use as a heading. */
    private static String inlineHtmlToMarkdown(String summary) {
        String result = summary
                // A markdown heading is already emphatic — bold would double up.
                .replaceAll("</?(b|strong)>", "")
                .replaceAll("</?(i|em)>", "_")
                .replaceAll("<code>([\\s\\S]*?)</code>", "`$1`");
        return unescapeEntities(result).strip();
    }

    private static String unescapeEntities(String value) {
        return value.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                // Ampersand last, so "&amp;lt;" survives as the literal "&lt;".
                .replace("&amp;", "&");
    }

    /** Collapse the blank-line runs that dropped marker blocks leave behind. */
    private static String tidy(String value) {
        return EXCESS_BLANK_LINES.matcher(value).replaceAll("\n\n").strip() + "\n";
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
