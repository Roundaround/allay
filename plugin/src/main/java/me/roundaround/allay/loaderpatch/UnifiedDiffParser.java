package me.roundaround.allay.loaderpatch;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parse a NeoForge or Forge unified-diff patch (one file per patch)
 * into a {@link UnifiedDiffPatch}. SPEC §5.20.
 *
 * <h2>Accepted dialects</h2>
 *
 * <ul>
 *   <li><strong>Standard unified diff</strong> — hunk header
 *       {@code @@ -oldStart,oldCount +newStart,newCount @@} with
 *       integers on both sides. Forge ships this form.</li>
 *   <li><strong>NeoForge "implicit new-start"</strong> — hunk header
 *       {@code @@ -oldStart,oldCount +_,newCount @@} where {@code _}
 *       replaces the new-side starting line. NeoForge's patch tooling
 *       writes this so a patch survives drift on the original-side
 *       baseline without needing the new-side number recomputed.
 *       The applier ignores the new-side start entirely (it walks
 *       running drift instead), so the placeholder is harmless.</li>
 * </ul>
 *
 * <p>Both dialects allow the count to be omitted when it equals 1
 * (standard unified-diff shorthand: {@code @@ -10 +10 @@} ≡
 * {@code @@ -10,1 +10,1 @@}). The parser normalizes to explicit
 * counts in the returned model.
 *
 * <h2>Validation</h2>
 *
 * Failures throw {@link PatchParseException} with the offending line
 * number + content embedded. Catch sites in
 * {@link me.roundaround.allay.loaderpatch.ApplyLoaderPatchesTask}
 * re-throw with the patch's relative path attached so the build error
 * names {@code patches/net/minecraft/.../Foo.java.patch} actionably.
 */
public final class UnifiedDiffParser {

    private static final Pattern OLD_HEADER = Pattern.compile("^--- a/(.+)$");
    private static final Pattern NEW_HEADER = Pattern.compile("^\\+\\+\\+ b/(.+)$");
    /**
     * Hunk header. Matches both standard ({@code +123,7}) and NeoForge
     * implicit-new-start ({@code +_,7}). The capture groups are:
     * <ol>
     *   <li>old start</li>
     *   <li>old count (or null when omitted)</li>
     *   <li>new start as text (digits or {@code _}); {@code _} maps
     *       to {@code -1} in the returned model</li>
     *   <li>new count (or null when omitted)</li>
     * </ol>
     * Trailing text after the closing {@code @@} (a "section heading"
     * that some diff tools emit) is allowed and discarded.
     */
    private static final Pattern HUNK_HEADER = Pattern.compile(
            "^@@ -(\\d+)(?:,(\\d+))? \\+(_|\\d+)(?:,(\\d+))? @@.*$");

    private UnifiedDiffParser() {
    }

    /**
     * Parse one unified-diff patch body. Caller supplies the patch's
     * relative path inside the userdev {@code patches/} tree
     * (e.g. {@code net/minecraft/client/Minecraft.java}) — used as
     * the fallback target path when the patch's own
     * {@code --- a/...} / {@code +++ b/...} headers are absent.
     */
    public static UnifiedDiffPatch parse(String relPath, String body) {
        String[] lines = body.split("\n", -1);
        String targetPath = relPath;
        List<UnifiedDiffPatch.Hunk> hunks = new ArrayList<>();

        int i = 0;
        // Skip past any leading "Index:" / "diff --git" / blank lines
        // before the first ---/+++ pair. Neither NeoForge nor Forge
        // currently emits those, but accepting them keeps the parser
        // robust against alt-format patch trees a future loader might
        // ship.
        while (i < lines.length) {
            String line = lines[i];
            Matcher m = OLD_HEADER.matcher(line);
            if (m.find()) {
                targetPath = m.group(1);
                i++;
                break;
            }
            if (line.startsWith("@@")) {
                // No --- header at all — accept and fall through to the
                // hunk loop with the caller-supplied relPath as target.
                break;
            }
            i++;
        }
        if (i < lines.length) {
            String maybeNew = lines[i];
            Matcher m = NEW_HEADER.matcher(maybeNew);
            if (m.find()) {
                // +++ b/ usually matches --- a/ but if the patch
                // renames a file the new-side path wins. Loader
                // patches don't rename, but honor it for correctness.
                targetPath = m.group(1);
                i++;
            }
        }

        while (i < lines.length) {
            String line = lines[i];
            if (line.isEmpty()) {
                i++;
                continue;
            }
            Matcher h = HUNK_HEADER.matcher(line);
            if (!h.matches()) {
                throw new PatchParseException(
                        "Expected hunk header at line " + (i + 1) + ", got: " + line);
            }
            int oldStart = Integer.parseInt(h.group(1));
            int oldCount = h.group(2) == null ? 1 : Integer.parseInt(h.group(2));
            String newStartTok = h.group(3);
            int newStart = "_".equals(newStartTok) ? -1 : Integer.parseInt(newStartTok);
            int newCount = h.group(4) == null ? 1 : Integer.parseInt(h.group(4));
            i++;

            List<String> body2 = new ArrayList<>();
            int oldSeen = 0;
            int newSeen = 0;
            while (i < lines.length && (oldSeen < oldCount || newSeen < newCount)) {
                String h2 = lines[i];
                // An empty trailing line in the source can legitimately
                // appear as a bare "" in the diff (no leading space).
                // Treat as a context line.
                if (h2.isEmpty()) {
                    body2.add(" ");
                    oldSeen++;
                    newSeen++;
                    i++;
                    continue;
                }
                char marker = h2.charAt(0);
                switch (marker) {
                    case ' ' -> {
                        body2.add(h2);
                        oldSeen++;
                        newSeen++;
                    }
                    case '-' -> {
                        body2.add(h2);
                        oldSeen++;
                    }
                    case '+' -> {
                        body2.add(h2);
                        newSeen++;
                    }
                    case '\\' -> {
                        // "\ No newline at end of file" marker — pure
                        // metadata, doesn't advance either side.
                        body2.add(h2);
                    }
                    default -> {
                        // Unknown marker → hunk is over, treat this
                        // line as the start of the next section.
                        break;
                    }
                }
                if (body2.isEmpty() || body2.get(body2.size() - 1).charAt(0) != marker
                        && marker != ' ' && marker != '-' && marker != '+' && marker != '\\') {
                    break;
                }
                i++;
            }
            hunks.add(new UnifiedDiffPatch.Hunk(oldStart, oldCount, newStart, newCount, body2));
        }

        return new UnifiedDiffPatch(targetPath, List.copyOf(hunks));
    }

    /**
     * Thrown when the parser hits a malformed line. Surfaced by the
     * task layer with the patch file path prepended.
     */
    public static final class PatchParseException extends RuntimeException {
        public PatchParseException(String message) {
            super(message);
        }
    }
}
