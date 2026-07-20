package me.roundaround.allay.config;

import org.gradle.api.logging.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Stages a built mod jar into a loader's {@code <runDir>/mods/} directory for a
 * dev/test launch (Option B), removing any PRIOR VERSION of the same
 * artifact first.
 *
 * <p>Allay owns {@code run/mods/} outright — it is gitignored, ephemeral, and the
 * only jars in it are the ones Allay stages: the consumer mod jar (from
 * {@link RunConfigConfigurator}) and, for game-test runs, the relocated
 * {@code gametestShadowJar} (from {@link GameTestConfigurator}). Both staging
 * paths previously copied with {@code REPLACE_EXISTING}, which overwrites a jar of
 * the <em>same</em> filename but leaves a jar of a <em>different</em> filename
 * untouched. So bumping the mod version (the version is part of the archive name,
 * e.g. {@code mymod-1.0.0.jar} → {@code mymod-1.0.1.jar}) left the old jar behind,
 * and every loader's mods-folder locator then discovered BOTH and tried to boot
 * two copies of the mod ("duplicate mod" / mod-already-loaded errors).
 *
 * <p>The fix: before copying, delete the stale prior-version siblings of exactly
 * the artifact being staged — same archive stem (base name [+ appendix]) and same
 * classifier, differing only in the version segment (see
 * {@link #staleVersionedSiblings}). Keying on the classifier is what lets the two
 * artifacts that share a base name but live side by side — the consumer jar
 * ({@code mymod-<ver>.jar}, no classifier) and the game-test jar
 * ({@code mymod-<ver>-gametest.jar}) — each prune only their own prior versions
 * without sweeping away the other.
 */
final class RunModsStaging {
    private RunModsStaging() {
    }

    /**
     * Stage {@code built} into {@code modsDir}, first deleting any prior-version
     * sibling of the same artifact identity. {@code version}, {@code classifier},
     * and {@code extension} are the {@code AbstractArchiveTask} archive components
     * of {@code built}; they pin down exactly which existing jars are prior
     * versions of this one. A {@code null}/empty {@code classifier} means the
     * artifact carries no classifier (the consumer jar).
     */
    static void stage(File modsDir, File built, String version, String classifier,
            String extension, Logger log) {
        if (!modsDir.exists() && !modsDir.mkdirs()) {
            throw new RuntimeException("Could not create run/mods dir: " + modsDir);
        }
        String currentName = built.getName();

        String[] present = modsDir.list();
        List<String> existing = present == null ? List.of() : Arrays.asList(present);
        for (String stale : staleVersionedSiblings(existing, currentName, version, classifier, extension)) {
            File staleJar = new File(modsDir, stale);
            if (staleJar.delete()) {
                log.lifecycle("Allay: removed stale staged mod jar {} from run/mods (superseded by {})",
                        stale, currentName);
            } else if (staleJar.exists()) {
                // Non-fatal: a leftover prior version that won't delete (e.g. a
                // lock on Windows) would still be discovered as a duplicate, but
                // failing the run over it is worse than letting the launch surface
                // the duplicate-mod error itself.
                log.warn("Allay: could not delete stale staged mod jar {} from run/mods", staleJar);
            }
        }

        File staged = new File(modsDir, currentName);
        try {
            Files.copy(built.toPath(), staged.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new RuntimeException("Could not stage mod jar to " + staged, e);
        }
    }

    /**
     * Remove the jar that {@link #stage} would place for this artifact identity —
     * the {@code currentName} jar plus any prior-version sibling of it — from
     * {@code modsDir}, without staging anything in its place. Used by the
     * {@code *NoMod} run tasks for the consumer jar and by every non-game-test
     * run for the {@code -gametest} sibling: under Option B mods are delivered
     * as staged jars in {@code run/mods/}, not on the classpath, so excluding
     * one has to mean "the mods dir holds no such jar", not merely "don't add
     * one" — otherwise a jar a prior run staged lingers and the loader still
     * discovers it. Same artifact-identity matching as
     * {@link #staleVersionedSiblings} (so differently-classified siblings and
     * unrelated jars are left alone); a no-op if the dir or jar is absent.
     * {@code reason} labels the removal in the log line.
     */
    static void unstage(File modsDir, String currentName, String version, String classifier,
            String extension, String reason, Logger log) {
        if (!modsDir.isDirectory()) {
            return;
        }
        String[] present = modsDir.list();
        List<String> existing = present == null ? List.of() : Arrays.asList(present);
        List<String> toRemove = new ArrayList<>(
                staleVersionedSiblings(existing, currentName, version, classifier, extension));
        if (existing.contains(currentName)) {
            toRemove.add(currentName);
        }
        for (String name : toRemove) {
            File jar = new File(modsDir, name);
            if (jar.delete()) {
                log.lifecycle("Allay: removed staged mod jar {} from run/mods ({})", name, reason);
            } else if (jar.exists()) {
                log.warn("Allay: could not delete staged mod jar {} from run/mods", jar);
            }
        }
    }

    /**
     * Remove the {@code -gametest} sibling of the consumer jar ({@code
     * consumerName} with the consumer's own classifier suffix swapped for
     * {@code -gametest}) plus its prior versions. The game-test tasks re-stage
     * the jar on every launch, so the plain run tasks unstage it here — a
     * leftover test jar would otherwise be discovered as a real mod on every
     * {@code runClient} and put the game-test harness in the mods list.
     */
    static void unstageGameTestSibling(File modsDir, String consumerName, String version,
            String consumerClassifier, String extension, Logger log) {
        String ext = (extension == null || extension.isEmpty()) ? "jar" : extension;
        boolean hasClassifier = consumerClassifier != null && !consumerClassifier.isEmpty();
        String consumerSuffix = (hasClassifier ? "-" + consumerClassifier : "") + "." + ext;
        if (!consumerName.endsWith(consumerSuffix)) {
            return;
        }
        String gametestName = consumerName.substring(0, consumerName.length() - consumerSuffix.length())
                + "-gametest." + ext;
        unstage(modsDir, gametestName, version, "gametest", ext, "not a game-test run", log);
    }

    /**
     * From {@code existingNames} (the bare filenames currently in {@code modsDir}),
     * pick the prior-version siblings of {@code currentName} — the jars that are
     * the same staged artifact at a different version and would therefore boot as
     * duplicate copies alongside it.
     *
     * <p>A Gradle archive name is {@code <base>[-<appendix>]-<version>[-<classifier>].<ext>}.
     * Given the {@code version}, {@code classifier}, and {@code extension} of the
     * jar being staged, {@code currentName} decomposes into a fixed
     * {@code head} (everything up to and including the dash before the version)
     * and a fixed {@code classifierSuffix} ({@code [-classifier].ext}). A prior
     * version is any other file sharing that exact {@code head} and
     * {@code classifierSuffix} whose remaining middle segment — the candidate's own
     * version — is a plain version token.
     *
     * <p>"Plain version token" = non-empty and containing no {@code '-'}. That
     * single guard is what separates the no-classifier consumer jar from the
     * {@code -gametest} jar staged beside it: cleaning {@code mymod-1.0.0.jar}
     * (head {@code mymod-}, suffix {@code .jar}) must NOT treat
     * {@code mymod-2.0.0-gametest.jar} as a prior version, and indeed its middle
     * {@code 2.0.0-gametest} contains a {@code '-'} so it is skipped. (The
     * game-test cleanup is naturally exclusive the other way: its suffix
     * {@code -gametest.jar} never matches the plain consumer jar.) The price is
     * that a hyphenated version string (e.g. {@code 1.0.0-SNAPSHOT}) is treated
     * conservatively — its prior versions are left in place rather than risk
     * deleting a differently-classified sibling — which degrades to the old
     * leave-it-behind behavior for that one case, never to a wrong deletion.
     *
     * <p>If {@code currentName} doesn't decompose as expected (no version, or a
     * name shape that doesn't end with the derived suffix), returns empty — we
     * stage without cleanup rather than guess.
     */
    static List<String> staleVersionedSiblings(List<String> existingNames, String currentName,
            String version, String classifier, String extension) {
        String ext = (extension == null || extension.isEmpty()) ? "jar" : extension;
        boolean hasClassifier = classifier != null && !classifier.isEmpty();
        String classifierSuffix = (hasClassifier ? "-" + classifier : "") + "." + ext;

        if (version == null || version.isEmpty() || !currentName.endsWith(classifierSuffix)) {
            return List.of();
        }
        String stem = currentName.substring(0, currentName.length() - classifierSuffix.length());
        if (!stem.endsWith(version)) {
            return List.of();
        }
        String head = stem.substring(0, stem.length() - version.length());

        List<String> stale = new ArrayList<>();
        for (String name : existingNames) {
            if (name.equals(currentName)
                    || !name.startsWith(head)
                    || !name.endsWith(classifierSuffix)) {
                continue;
            }
            String middle = name.substring(head.length(), name.length() - classifierSuffix.length());
            if (!middle.isEmpty() && middle.indexOf('-') < 0) {
                stale.add(name);
            }
        }
        return stale;
    }
}
