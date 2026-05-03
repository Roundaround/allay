package me.roundaround.allay.util;

/**
 * Small grab-bag of pure-string utilities reused across the plugin.
 * Methods here must stay free of Gradle/IO concerns so they can be
 * exercised under plain unit tests.
 */
public final class Util {

    private Util() {
    }

    /**
     * Convert any identifier-shaped input to {@code UPPER_SNAKE_CASE}.
     *
     * <p>Splits at camelCase boundaries; treats consecutive caps as a single
     * acronym chunk, splitting only at the boundary with the next word
     * ({@code XMLParser → XML_PARSER}, {@code fooXMLParser → FOO_XML_PARSER}).
     * Non-alphanumeric runs collapse to a single underscore. Trailing
     * underscores are stripped.
     *
     * <p>Ported verbatim from {@code ../roundalib-gradle/util/Util.java}.
     */
    public static String toUpperSnakeCase(String name) {
        if (name == null) {
            throw new IllegalArgumentException("name must not be null");
        }
        StringBuilder result = new StringBuilder();
        char delimiter = '_';
        char[] chars = name.toCharArray();

        for (int i = 0; i < chars.length; i++) {
            char c = chars[i];
            if (Character.isLetterOrDigit(c)) {
                if (Character.isUpperCase(c)) {
                    if (!isEmptyOrEndsWith(result, delimiter)) {
                        result.append(delimiter);
                    }

                    StringBuilder capsBuilder = new StringBuilder(String.valueOf(c));
                    for (int j = i + 1; j < chars.length && isUpperCaseOrDigit(chars[j]); j++, i++) {
                        capsBuilder.append(chars[j]);
                    }

                    if (capsBuilder.length() == 1 || i == chars.length - 1
                            || !Character.isLetterOrDigit(chars[i + 1])) {
                        result.append(capsBuilder);
                    } else {
                        String caps = capsBuilder.toString();
                        result.append(caps, 0, caps.length() - 1);
                        result.append(delimiter);
                        result.append(caps.charAt(caps.length() - 1));
                    }
                } else {
                    result.append(c);
                }
            } else if (!isEmptyOrEndsWith(result, delimiter)) {
                result.append(delimiter);
            }
        }

        return result.toString().toUpperCase().replaceAll("_+$", "");
    }

    /** Convert a dotted Java namespace to its filesystem path equivalent. */
    public static String namespaceToPath(String namespace) {
        if (namespace == null) {
            throw new IllegalArgumentException("namespace must not be null");
        }
        return namespace.replace(".", "/");
    }

    /**
     * Replace the patch component of a semver-shaped version with a wildcard
     * suffix. Used to derive a forgiving {@code depends.minecraft} dep range
     * from a specific {@code minecraft_version} (SPEC §5.5).
     *
     * <ul>
     *   <li>{@code 1.21.2 → 1.21.*}</li>
     *   <li>{@code 26.1 → 26.1.*} (no patch present → still a major.minor.* mask)</li>
     *   <li>Anything with fewer than two dotted parts → just {@code "*"}.</li>
     * </ul>
     *
     * <p>Ported from the predecessor's {@code Util.replacePatchWithWildcard}.
     */
    public static String replacePatchWithWildcard(String semVer) {
        if (semVer == null) {
            return "*";
        }
        String[] parts = semVer.split("\\.");
        if (parts.length < 2) {
            return "*";
        }
        return parts[0] + "." + parts[1] + ".*";
    }

    private static boolean isUpperCaseOrDigit(char c) {
        return Character.isLetterOrDigit(c) && (Character.isUpperCase(c) || Character.isDigit(c));
    }

    private static boolean isEmptyOrEndsWith(StringBuilder builder, char c) {
        return builder.isEmpty() || builder.charAt(builder.length() - 1) == c;
    }
}
