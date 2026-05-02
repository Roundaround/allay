package me.roundaround.allay.game;

import java.util.List;

/**
 * Evaluates Mojang's library inclusion rules against the current platform
 * (SPEC §5.15 step 4).
 *
 * <p>Algorithm matches the launcher: when a library has any rules,
 * inclusion defaults to <em>denied</em>; iterate through rules in order
 * and apply each one's {@code action} ({@code "allow"} or
 * {@code "disallow"}) to the current state if its OS conditions match.
 * The final state determines inclusion. A library with no rules is
 * unconditionally included.
 *
 * <p>Only OS {@code name} and {@code arch} matching is implemented;
 * {@code version} (a regex) and feature flags are out of scope for
 * Phase 5 and would only matter for legacy MC versions Allay doesn't
 * target.
 */
public final class RuleEvaluator {

    private RuleEvaluator() {
    }

    public static boolean isAllowed(List<VersionMetadata.Rule> rules, OsInfo os) {
        if (rules == null || rules.isEmpty()) {
            return true;
        }
        boolean allowed = false;
        for (VersionMetadata.Rule rule : rules) {
            if (matchesOs(rule.os(), os)) {
                allowed = "allow".equals(rule.action());
            }
        }
        return allowed;
    }

    private static boolean matchesOs(VersionMetadata.OsRule osRule, OsInfo os) {
        if (osRule == null) {
            return true;
        }
        if (osRule.name() != null && !osRule.name().equals(os.name())) {
            return false;
        }
        return osRule.arch() == null || osRule.arch().equals(os.arch());
    }

    /** Normalised current-platform identifiers for matching against rule conditions. */
    public record OsInfo(String name, String arch) {

        public static OsInfo current() {
            return new OsInfo(detectOsName(), detectOsArch());
        }

        private static String detectOsName() {
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("win")) return "windows";
            if (os.contains("mac") || os.contains("darwin")) return "osx";
            return "linux";
        }

        private static String detectOsArch() {
            String arch = System.getProperty("os.arch", "");
            if ("amd64".equals(arch) || "x86_64".equals(arch)) return "x86_64";
            if ("aarch64".equals(arch) || "arm64".equals(arch)) return "aarch64";
            return arch;
        }
    }
}
