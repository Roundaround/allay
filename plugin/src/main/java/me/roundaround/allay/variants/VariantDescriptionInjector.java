package me.roundaround.allay.variants;

/**
 * Injects {@code "Mod variant: {variant}."} into a manifest's description
 * field right before the auto-added {@code "Built with Allay v..."} footer
 * (SPEC §5.10), preserving the line separator style already in use around
 * the footer.
 *
 * <p>Pure string utility shared by both the Fabric and TOML variant
 * updaters — they only differ in how they read and write the description
 * field, not in how the variant line is composed.
 */
final class VariantDescriptionInjector {

    private VariantDescriptionInjector() {
    }

    static String inject(String description, String variantName) {
        String variantLine = "Mod variant: " + variantName + ".";
        if (description == null || description.isEmpty()) {
            return variantLine;
        }
        int footerIdx = description.indexOf("Built with Allay v");
        if (footerIdx < 0) {
            // No footer present — append the variant line at the end with a space sep.
            return description + " " + variantLine;
        }
        // Detect the separator style sitting between the existing prose and the footer
        // so we re-use it for the injected line. Newline-style descriptions stay
        // multi-line; single-line descriptions stay single-line.
        String before = description.substring(0, footerIdx);
        String footer = description.substring(footerIdx);
        String separator = endsWithNewline(before) ? lastNewline(before) : " ";
        String trimmedBefore = before.replaceAll("[ \t\r\n]+$", "");
        if (trimmedBefore.isEmpty()) {
            return variantLine + separator + footer;
        }
        return trimmedBefore + separator + variantLine + separator + footer;
    }

    private static boolean endsWithNewline(String s) {
        return s.endsWith("\n") || s.endsWith("\r");
    }

    /** Return the trailing newline sequence ({@code \r\n}, {@code \n}, or {@code \r}). */
    private static String lastNewline(String s) {
        if (s.endsWith("\r\n")) return "\r\n";
        if (s.endsWith("\n")) return "\n";
        return "\r";
    }
}
