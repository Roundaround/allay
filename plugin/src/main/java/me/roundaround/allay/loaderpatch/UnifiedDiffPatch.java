package me.roundaround.allay.loaderpatch;

import java.util.List;

/**
 * In-memory model of one parsed unified-diff patch file (one source
 * file per patch, one or more hunks per patch). Produced by
 * {@link UnifiedDiffParser}; consumed by {@link UnifiedDiffApplier}.
 *
 * <p>The two patch dialects in scope are NeoForge's and Forge's
 * {@code patches/**}{@code /*.java.patch} sets. Both follow standard
 * unified-diff syntax with one quirk: NeoForge uses {@code _} as a
 * placeholder for the new-side starting line in the hunk header
 * (e.g. {@code @@ -268,7 +_,7 @@}). Both target paths relative to
 * the MC source root with the {@code a/} / {@code b/} convention.
 *
 * @param targetPath the file inside the decompile output this patch
 *                   modifies, e.g. {@code net/minecraft/client/Minecraft.java}
 * @param hunks      the hunks in declaration (file) order — applied
 *                   sequentially against the source
 */
public record UnifiedDiffPatch(String targetPath, List<Hunk> hunks) {

    /**
     * One {@code @@}-delimited hunk. The body holds the raw lines
     * (each starting with one of {@code ' '} context, {@code '-'}
     * delete, {@code '+'} add); apply-time logic walks them.
     *
     * @param oldStart    1-based starting line in the original file
     * @param oldCount    number of original-file lines covered
     * @param newStart    1-based starting line in the patched file, or
     *                    {@code -1} when the patch dialect uses a
     *                    placeholder ({@code _} in NeoForge). The
     *                    applier derives the effective offset from the
     *                    running drift instead — the placeholder isn't
     *                    a load-bearing input.
     * @param newCount    number of patched-file lines covered
     * @param lines       hunk body lines, each carrying its leading
     *                    one-char marker
     */
    public record Hunk(int oldStart, int oldCount, int newStart, int newCount, List<String> lines) {
    }
}
