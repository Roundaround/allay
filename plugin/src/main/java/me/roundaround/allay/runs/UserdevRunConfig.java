package me.roundaround.allay.runs;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

/**
 * One {@code runs.{type}} entry parsed from a NeoForge or Forge userdev
 * {@code config.json}. Field names mirror the JSON shape (see
 * {@code BUG_NEOFORGE_RUNCLIENT_WRONG_MAIN_AND_IGNORED_RUNS_CONFIG.md} for
 * a worked example) — {@code mainClass} ↔ {@code main}, plus the four
 * arg/env/sysprop carriers.
 *
 * <p>Strings inside {@link #args()}, {@link #environment()}, and (rarely)
 * {@link #systemProperties()} may contain {@code {token}} placeholders
 * (e.g. {@code {asset_index}}, {@code {assets_root}}, {@code {source_roots}},
 * {@code {natives}}). Substitution happens at task-execution time inside
 * {@code RunConfigConfigurator}'s argument providers so the build stays
 * configuration-cache friendly — the unresolved templates are what gets
 * serialized into the CC entry; the resolved strings are computed on each
 * task invocation.
 *
 * <p>{@link #empty()} is what callers get back when the userdev JAR or
 * its {@code runs} block is missing — {@link #isPresent()} returns
 * {@code false} on that sentinel and the caller falls back to
 * {@code LoaderProfile} defaults.
 */
public record UserdevRunConfig(
        String mainClass,
        List<String> args,
        List<String> jvmArgs,
        Map<String, String> systemProperties,
        Map<String, String> environment,
        boolean isClient,
        boolean isServer
) implements Serializable {

    public static UserdevRunConfig empty() {
        return new UserdevRunConfig(null, List.of(), List.of(), Map.of(), Map.of(), false, false);
    }

    public boolean isPresent() {
        return mainClass != null && !mainClass.isBlank();
    }
}
