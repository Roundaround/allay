package me.roundaround.allay.variants;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Textual analog of {@link ConstantsClassRewriter} for the sources JAR
 * (SPEC §5.10). Rewrites the right-hand side of
 * {@code ACTIVE_VARIANT = Variant.X;} to {@code ACTIVE_VARIANT = Variant.{newName};},
 * preserving whatever whitespace was around the assignment.
 *
 * <p>This operates on the {@code Constants.java} file inside the variant's
 * sources JAR; the bytecode JAR uses {@link ConstantsClassRewriter} for
 * the equivalent change.
 */
public final class ConstantsSourceRewriter {

    private static final Pattern PATTERN =
            Pattern.compile("(ACTIVE_VARIANT\\s*=\\s*)Variant\\.[A-Za-z_][A-Za-z0-9_]*(\\s*;)");

    private ConstantsSourceRewriter() {
    }

    public static String rewrite(String source, String newVariantConstantName) {
        if (source == null) {
            return null;
        }
        Matcher matcher = PATTERN.matcher(source);
        return matcher.replaceAll("$1Variant."
                + Matcher.quoteReplacement(newVariantConstantName) + "$2");
    }
}
