package me.roundaround.allay.install;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Locale;

/**
 * Evaluates Mojang launch profile {@code rules} blocks against the current
 * host environment. Rules gate library entries, JVM args, and game args by
 * OS name / arch / version and by launcher-provided features. Features
 * (e.g. {@code is_demo_user}, {@code has_custom_resolution}) all default
 * to {@code false} — Allay launches a vanilla dev session, no special
 * launcher modes apply.
 */
final class RuleResolver {

    private RuleResolver() {}

    static boolean rulesAllow(JsonArray rules) {
        if (rules == null || rules.isEmpty()) {
            return true;
        }
        // Mojang semantics: default deny. Each rule with action=allow that
        // matches flips to allow; action=disallow that matches flips back
        // to disallow. Final state wins.
        boolean allowed = false;
        for (JsonElement r : rules) {
            JsonObject rule = r.getAsJsonObject();
            if (matches(rule)) {
                String action = rule.has("action") ? rule.get("action").getAsString() : "allow";
                allowed = "allow".equals(action);
            }
        }
        return allowed;
    }

    private static boolean matches(JsonObject rule) {
        if (rule.has("os")) {
            JsonObject os = rule.getAsJsonObject("os");
            String osName = currentOsName();
            String osArch = currentOsArch();
            if (os.has("name") && !os.get("name").getAsString().equals(osName)) {
                return false;
            }
            if (os.has("arch") && !os.get("arch").getAsString().equals(osArch)) {
                return false;
            }
            // versionRange / version: not enforced. Treated as match;
            // edge cases where the launcher gates on Windows 10.0.17134
            // boundary are not load-bearing for an Allay dev launch.
        }
        if (rule.has("features")) {
            // Allay never advertises launcher features (demo, quick-play,
            // custom resolution), so any feature-gated rule fails to match.
            return false;
        }
        return true;
    }

    private static String currentOsName() {
        String name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (name.contains("win")) return "windows";
        if (name.contains("mac") || name.contains("darwin")) return "osx";
        return "linux";
    }

    private static String currentOsArch() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (arch.equals("amd64") || arch.equals("x86_64")) return "x86_64";
        if (arch.equals("x86") || arch.equals("i386")) return "x86";
        if (arch.equals("aarch64") || arch.equals("arm64")) return "arm64";
        return arch;
    }
}
