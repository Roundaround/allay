package me.roundaround.allay.verify;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Evaluators for the two version-range dialects Allay emits into mod
 * manifests: Fabric's {@code depends} predicate syntax and the Maven
 * interval syntax NeoForge / Forge read out of {@code versionRange}.
 *
 * <p>Deliberately an independent implementation rather than a call back
 * into the code that produced the values. The verifier's job is to catch
 * a wrong derivation, and a checker that re-derives with the emitter's
 * own helper can only ever agree with it.
 *
 * <p>Everything here answers one question — <em>does this declared range
 * admit that version?</em> — which is enough to express the property that
 * matters: a mod must admit the Minecraft version it was built against
 * and must not admit the next Minecraft line.
 */
public final class VersionRanges {

    /**
     * Thrown when a declared range uses syntax this evaluator doesn't
     * model. Callers report it as a skipped check: silently treating an
     * uninterpretable predicate as "fine" is how leak 2 survived in the
     * first place.
     */
    public static final class UnsupportedSyntaxException extends RuntimeException {
        public UnsupportedSyntaxException(String message) {
            super(message);
        }
    }

    private VersionRanges() {
    }

    /**
     * The compatibility line a Minecraft version belongs to — its first
     * two components. {@code 26.1.2} and {@code 26.1} are one line.
     * Returns {@code null} when the id has no numeric minor to collapse
     * onto (snapshot ids like {@code 26w14a}).
     */
    public static String minorLine(String version) {
        String[] parts = split(version);
        if (parts.length < 2 || !isNumeric(parts[0]) || !isNumeric(parts[1])) {
            return null;
        }
        return parts[0] + "." + parts[1];
    }

    /**
     * The line immediately after {@link #minorLine(String)} — the first
     * version a build targeting {@code version} must NOT claim. Returns
     * {@code null} when no line can be derived.
     */
    public static String nextMinorLine(String version) {
        String line = minorLine(version);
        if (line == null) {
            return null;
        }
        String[] parts = split(line);
        return parts[0] + "." + (Integer.parseInt(parts[1]) + 1);
    }

    /**
     * Segment-wise version comparison. Numeric segments compare
     * numerically, everything else lexicographically; a missing segment
     * counts as {@code 0} against a numeric one.
     */
    public static int compare(String a, String b) {
        String[] left = split(a);
        String[] right = split(b);
        int len = Math.max(left.length, right.length);
        for (int i = 0; i < len; i++) {
            String l = i < left.length ? left[i] : null;
            String r = i < right.length ? right[i] : null;
            int cmp = compareSegment(l, r);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    /**
     * Evaluate a Fabric {@code depends} predicate against a version.
     *
     * <p>Grammar covered: {@code *}, wildcard prefixes ({@code 26.1.*}),
     * the comparison operators {@code >= > <= < =}, the tilde and caret
     * range shorthands, whitespace conjunction, and comma disjunction.
     */
    public static boolean fabricAdmits(String predicate, String version) {
        if (predicate == null || predicate.isBlank() || "*".equals(predicate.trim())) {
            return true;
        }
        for (String term : predicate.split(",")) {
            if (term.isBlank()) {
                continue;
            }
            boolean all = true;
            for (String atom : term.trim().split("\\s+")) {
                if (!fabricAtomAdmits(atom, version)) {
                    all = false;
                    break;
                }
            }
            if (all) {
                return true;
            }
        }
        return false;
    }

    /**
     * Evaluate a Maven interval against a version, the way FML's
     * {@code VersionRange.createFromVersionSpec} does.
     *
     * <p>A bare version with no brackets is Maven's "recommended
     * version" — a soft preference that admits everything, not an
     * equality constraint. Modelling it as such is the point: an
     * unbracketed {@code versionRange} is exactly as unbounded as
     * {@code [26.1,)} and has to be reported that way.
     */
    public static boolean mavenRangeAdmits(String range, String version) {
        if (range == null || range.isBlank()) {
            return true;
        }
        String trimmed = range.trim();
        if (trimmed.indexOf('[') < 0 && trimmed.indexOf('(') < 0) {
            return true;
        }
        List<String> intervals = splitIntervals(trimmed);
        for (String interval : intervals) {
            if (intervalAdmits(interval, version)) {
                return true;
            }
        }
        return false;
    }

    private static boolean fabricAtomAdmits(String atom, String version) {
        String token = atom.trim();
        if (token.isEmpty() || "*".equals(token)) {
            return true;
        }
        if (token.endsWith(".*")) {
            String prefix = token.substring(0, token.length() - 2);
            return version.equals(prefix) || version.startsWith(prefix + ".");
        }
        if (token.startsWith(">=")) {
            return compare(version, operand(token, 2)) >= 0;
        }
        if (token.startsWith("<=")) {
            return compare(version, operand(token, 2)) <= 0;
        }
        if (token.startsWith(">")) {
            return compare(version, operand(token, 1)) > 0;
        }
        if (token.startsWith("<")) {
            return compare(version, operand(token, 1)) < 0;
        }
        if (token.startsWith("=")) {
            return compare(version, operand(token, 1)) == 0;
        }
        if (token.startsWith("~")) {
            // ~A.B.C — up to but excluding A.(B+1).
            String base = operand(token, 1);
            String upper = nextMinorLine(base);
            if (upper == null) {
                throw new UnsupportedSyntaxException("tilde range over a non-numeric version: " + token);
            }
            return compare(version, base) >= 0 && compare(version, upper) < 0;
        }
        if (token.startsWith("^")) {
            // ^A.B.C — up to but excluding (A+1).
            String base = operand(token, 1);
            String[] parts = split(base);
            if (parts.length == 0 || !isNumeric(parts[0])) {
                throw new UnsupportedSyntaxException("caret range over a non-numeric version: " + token);
            }
            String upper = String.valueOf(Integer.parseInt(parts[0]) + 1);
            return compare(version, base) >= 0 && compare(version, upper) < 0;
        }
        if (Character.isDigit(token.charAt(0))) {
            return compare(version, token) == 0;
        }
        throw new UnsupportedSyntaxException("unrecognized Fabric version predicate: " + token);
    }

    private static String operand(String token, int prefixLength) {
        String operand = token.substring(prefixLength).trim();
        if (operand.isEmpty()) {
            throw new UnsupportedSyntaxException("version predicate with no operand: " + token);
        }
        return operand;
    }

    /** Splits {@code [1,2),[3,4)} into its bracketed intervals. */
    private static List<String> splitIntervals(String range) {
        List<String> intervals = new ArrayList<>();
        int start = -1;
        for (int i = 0; i < range.length(); i++) {
            char c = range.charAt(i);
            if (c == '[' || c == '(') {
                if (start >= 0) {
                    throw new UnsupportedSyntaxException("nested interval in version range: " + range);
                }
                start = i;
            } else if (c == ']' || c == ')') {
                if (start < 0) {
                    throw new UnsupportedSyntaxException("unbalanced interval in version range: " + range);
                }
                intervals.add(range.substring(start, i + 1));
                start = -1;
            } else if (start < 0 && c != ',' && !Character.isWhitespace(c)) {
                throw new UnsupportedSyntaxException("stray text between intervals in version range: " + range);
            }
        }
        if (start >= 0) {
            throw new UnsupportedSyntaxException("unterminated interval in version range: " + range);
        }
        return intervals;
    }

    private static boolean intervalAdmits(String interval, String version) {
        boolean lowerInclusive = interval.charAt(0) == '[';
        boolean upperInclusive = interval.charAt(interval.length() - 1) == ']';
        String body = interval.substring(1, interval.length() - 1);
        int comma = body.indexOf(',');
        if (comma < 0) {
            // [1.0] — a pinned single version.
            String pinned = body.trim();
            return !pinned.isEmpty() && compare(version, pinned) == 0;
        }
        String lower = body.substring(0, comma).trim();
        String upper = body.substring(comma + 1).trim();
        if (!lower.isEmpty()) {
            int cmp = compare(version, lower);
            if (cmp < 0 || (cmp == 0 && !lowerInclusive)) {
                return false;
            }
        }
        if (!upper.isEmpty()) {
            int cmp = compare(version, upper);
            return cmp < 0 || (cmp == 0 && upperInclusive);
        }
        return true;
    }

    private static int compareSegment(String left, String right) {
        if (left == null && right == null) {
            return 0;
        }
        if (left == null) {
            return isNumeric(right) ? compareNumeric("0", right) : -1;
        }
        if (right == null) {
            return isNumeric(left) ? compareNumeric(left, "0") : 1;
        }
        if (isNumeric(left) && isNumeric(right)) {
            return compareNumeric(left, right);
        }
        return left.compareToIgnoreCase(right);
    }

    private static int compareNumeric(String left, String right) {
        return Long.compare(Long.parseLong(left), Long.parseLong(right));
    }

    private static String[] split(String version) {
        if (version == null || version.isBlank()) {
            return new String[0];
        }
        return version.trim().toLowerCase(Locale.ROOT).split("[.\\-+]");
    }

    private static boolean isNumeric(String segment) {
        if (segment == null || segment.isEmpty() || segment.length() > 18) {
            return false;
        }
        for (int i = 0; i < segment.length(); i++) {
            if (!Character.isDigit(segment.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
