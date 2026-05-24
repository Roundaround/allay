package me.roundaround.allay.install;

import java.nio.file.Path;
import java.util.List;

/**
 * Parsed and rule-resolved Mojang launch profile. Combines the loader's
 * profile with its {@code inheritsFrom} parent into a single flat view
 * containing only entries relevant to the current OS.
 *
 * @param mainClass            Launch profile's {@code mainClass}.
 * @param jvmArgs              Rule-resolved JVM arg list. {@code ${variable}}
 *                             placeholders are kept verbatim — runtime
 *                             substitution happens at launch time.
 * @param gameArgs             Rule-resolved game arg list. Same placeholder
 *                             contract as {@code jvmArgs}.
 * @param classpath            Absolute paths to every jar that should be
 *                             on the launch classpath, in order.
 * @param vanillaMinecraftJar  Vanilla Minecraft client jar — the inherited
 *                             profile's {@code <id>.jar}. Loader-specific
 *                             patched-MC overrides live in {@link #classpath}
 *                             (NeoForge) or are FML-loaded at runtime via
 *                             {@code -DlibraryDirectory=...}.
 */
public record LaunchProfile(
        String mainClass,
        List<String> jvmArgs,
        List<String> gameArgs,
        List<Path> classpath,
        Path vanillaMinecraftJar) {
}
