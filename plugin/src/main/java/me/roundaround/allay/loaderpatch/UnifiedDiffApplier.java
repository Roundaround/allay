package me.roundaround.allay.loaderpatch;

import java.util.ArrayList;
import java.util.List;

/**
 * Apply a {@link UnifiedDiffPatch} against an in-memory source file.
 *
 * <h2>Matching strategy</h2>
 *
 * The patch hunks list a 1-based {@code oldStart} line. We try the
 * literal position first; if the context + delete lines don't match
 * exactly there, we walk outward with a small fuzz window and try
 * each candidate offset. The first offset where every context line
 * AND every {@code '-'} delete line matches the source verbatim wins;
 * any further offset that ALSO matches is ambiguous and fails the
 * patch loudly. This is the same fuzz semantics standard {@code patch(1)}
 * applies; the bound is conservative (32 lines) because loader
 * patches ship against a pinned MC baseline and shouldn't drift more
 * than a tiny amount from decompiled-Vineflower line numbering.
 *
 * <h2>Failure shape</h2>
 *
 * Any hunk that can't apply (zero matches OR multiple matches) throws
 * {@link PatchApplyException} naming the hunk index + the expected
 * old-side content. Catch sites in
 * {@link me.roundaround.allay.loaderpatch.ApplyLoaderPatchesTask}
 * re-throw with the patch file path + loader + MC version prepended
 * so the build error is actionable.
 */
public final class UnifiedDiffApplier {

    /**
     * Half-width of the fuzz search window around each hunk's expected
     * 0-based position. Standard {@code patch(1)} uses 2 lines of fuzz
     * by default and up to ~3 hunks worth at maximum; we use a much
     * wider window because Allay's Vineflower output diverges from
     * NeoForge / Forge's patch baselines in per-file ways we don't yet
     * fully normalize — the patch's coordinates can land hundreds of
     * lines off from where the matching content actually lives in our
     * output. The applier's ambiguity check (loud throw when more than
     * one offset matches) defends against false positives in the wider
     * window. 200 is empirically the smallest value that lets the NeoForge
     * 26.1.2.41-beta patch set apply against AL-011's
     * vineflower-plugins-enabled output; revisit when AL-046 lands the
     * client+server jar-merge step (PROCESS_MINECRAFT_JAR equivalent)
     * which may close the remaining per-file drift entirely and let us
     * drop the window back to the standard ~32.
     */
    private static final int FUZZ_WINDOW = 200;

    private UnifiedDiffApplier() {
    }

    public static List<String> apply(List<String> source, UnifiedDiffPatch patch) {
        List<String> out = new ArrayList<>(source);
        // Two drift accumulators are load-bearing:
        //   patchImpact = sum of (newCount - oldCount) for hunks applied so
        //                 far. Tracks net line growth caused by this patch.
        //   baselineDrift = sum of (actualIdx - preferredIdx) for hunks
        //                   applied so far. Tracks divergence between OUR
        //                   source and the baseline the patch was generated
        //                   against — captures whatever per-file drift the
        //                   fuzz matcher absorbed.
        // The next hunk's preferred 0-based index is therefore
        //   (oldStart - 1) + patchImpact + baselineDrift.
        // Without baselineDrift, a hunk that fuzz-matches earlier in our
        // source than the patch declares would push every subsequent hunk
        // toward the patch's coordinates instead of OUR file's drifted
        // coordinates — and once the cumulative miss exceeds FUZZ_WINDOW
        // the late hunks fail to apply even though the matching content is
        // sitting right there in the source. This is the exact failure
        // shape AL-046 Phase 1 hit on GlCommandEncoder hunk #4.
        int patchImpact = 0;
        int baselineDrift = 0;
        int hunkIndex = 0;
        for (UnifiedDiffPatch.Hunk hunk : patch.hunks()) {
            hunkIndex++;
            int preferredIdx = (hunk.oldStart() - 1) + patchImpact + baselineDrift;
            int actualIdx = locate(out, hunk, preferredIdx, hunkIndex);
            applyAt(out, actualIdx, hunk);
            baselineDrift += (actualIdx - preferredIdx);
            patchImpact += (hunk.newCount() - hunk.oldCount());
        }
        return out;
    }

    /**
     * Find the unique offset at which {@code hunk}'s old-side lines
     * (context + deletes) match {@code source}. Searches the literal
     * position first, then expands by +/- 1, +/- 2, … up to
     * {@link #FUZZ_WINDOW}. Returns the matching 0-based list index.
     *
     * @throws PatchApplyException when the count of matching positions
     *                             isn't exactly 1.
     */
    private static int locate(List<String> source, UnifiedDiffPatch.Hunk hunk, int preferred, int hunkIndex) {
        List<String> oldSide = oldSide(hunk);
        if (oldSide.isEmpty()) {
            // Pure-insert hunk (only '+' lines). The 1-based oldStart
            // is the line BEFORE which the inserts go in the original
            // file — convert to 0-based directly. No fuzz needed.
            return Math.max(0, Math.min(preferred, source.size()));
        }
        // Distance-0 first, then symmetric expansion. matchesAt enforces
        // exact equality, so duplicate matches at different fuzz radii
        // is the ambiguity case.
        List<Integer> hits = new ArrayList<>(2);
        for (int delta = 0; delta <= FUZZ_WINDOW; delta++) {
            tryAdd(source, oldSide, preferred + delta, hits);
            if (delta != 0) {
                tryAdd(source, oldSide, preferred - delta, hits);
            }
            if (hits.size() > 1) {
                throw new PatchApplyException(
                        "Hunk #" + hunkIndex + " applies ambiguously at lines "
                                + (hits.get(0) + 1) + " and " + (hits.get(1) + 1)
                                + " (preferred " + (preferred + 1) + ").");
            }
        }
        if (hits.isEmpty()) {
            throw new PatchApplyException(
                    "Hunk #" + hunkIndex + " did not match at line " + (preferred + 1)
                            + " (or within +/- " + FUZZ_WINDOW + " lines). Expected old-side:\n"
                            + indent(oldSide));
        }
        return hits.get(0);
    }

    private static void tryAdd(List<String> source, List<String> oldSide, int idx, List<Integer> hits) {
        if (idx < 0 || idx + oldSide.size() > source.size()) {
            return;
        }
        if (matchesAt(source, oldSide, idx)) {
            hits.add(idx);
        }
    }

    private static boolean matchesAt(List<String> source, List<String> oldSide, int idx) {
        for (int i = 0; i < oldSide.size(); i++) {
            if (!source.get(idx + i).equals(oldSide.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** The original-side lines of the hunk (context + deletes), stripped of markers. */
    private static List<String> oldSide(UnifiedDiffPatch.Hunk hunk) {
        List<String> out = new ArrayList<>(hunk.oldCount());
        for (String line : hunk.lines()) {
            if (line.isEmpty()) continue;
            char m = line.charAt(0);
            if (m == ' ' || m == '-') {
                out.add(line.substring(1));
            }
        }
        return out;
    }

    /**
     * Mutate {@code source} in place: delete the {@code oldCount}
     * lines starting at {@code idx}, then insert the new-side
     * (context + adds) at the same position.
     */
    private static void applyAt(List<String> source, int idx, UnifiedDiffPatch.Hunk hunk) {
        // Delete the entire old-side window first. oldSide.size() is
        // guaranteed equal to hunk.oldCount() by the parser.
        List<String> oldSide = oldSide(hunk);
        for (int i = 0; i < oldSide.size(); i++) {
            source.remove(idx);
        }
        List<String> newSide = new ArrayList<>(hunk.newCount());
        for (String line : hunk.lines()) {
            if (line.isEmpty()) continue;
            char m = line.charAt(0);
            if (m == ' ' || m == '+') {
                newSide.add(line.substring(1));
            }
        }
        source.addAll(idx, newSide);
    }

    private static String indent(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            sb.append("    ").append(line).append('\n');
        }
        return sb.toString();
    }

    /**
     * Thrown when a hunk can't be applied (no match, ambiguous match,
     * or boundary violation). Surfaced by the task layer with the
     * loader / MC-version / patch-path context prepended.
     */
    public static final class PatchApplyException extends RuntimeException {
        public PatchApplyException(String message) {
            super(message);
        }
    }
}
