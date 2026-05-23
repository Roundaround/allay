package me.roundaround.allay.loaderpatch;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnifiedDiffApplierTest {

    @Test
    void appliesSingleHunkAtExactPosition() {
        List<String> source = Arrays.asList(
                "line1",
                "line2",
                "line3",
                "line4");
        UnifiedDiffPatch patch = UnifiedDiffParser.parse("x.patch", """
                --- a/x
                +++ b/x
                @@ -2,2 +2,3 @@
                 line2
                -line3
                +modified3
                +inserted
                """);
        List<String> out = UnifiedDiffApplier.apply(source, patch);
        assertEquals(List.of("line1", "line2", "modified3", "inserted", "line4"), out);
    }

    @Test
    void appliesMultipleHunksWithDrift() {
        List<String> source = Arrays.asList("a", "b", "c", "d", "e", "f", "g", "h");
        UnifiedDiffPatch patch = UnifiedDiffParser.parse("x.patch", """
                --- a/x
                +++ b/x
                @@ -2,1 +2,2 @@
                -b
                +B1
                +B2
                @@ -5,1 +5,1 @@
                -e
                +E
                """);
        List<String> out = UnifiedDiffApplier.apply(source, patch);
        // Hunk 1 adds 1 line; second hunk's reported -5 should resolve
        // to source position 5 + drift(+1) = 6 (0-based 5), i.e. "e".
        assertEquals(List.of("a", "B1", "B2", "c", "d", "E", "f", "g", "h"), out);
    }

    @Test
    void rejectsHunkWithNoMatch() {
        List<String> source = Arrays.asList("a", "b", "c");
        UnifiedDiffPatch patch = UnifiedDiffParser.parse("x.patch", """
                --- a/x
                +++ b/x
                @@ -1,1 +1,1 @@
                -zzz
                +yyy
                """);
        UnifiedDiffApplier.PatchApplyException ex = assertThrows(
                UnifiedDiffApplier.PatchApplyException.class,
                () -> UnifiedDiffApplier.apply(source, patch));
        assertTrue(ex.getMessage().contains("Hunk #1"));
        assertTrue(ex.getMessage().contains("zzz"));
    }

    @Test
    void fuzzMatchesWithinSmallWindow() {
        // Source has the matching block at line 5, but patch claims line 3.
        // Within FUZZ_WINDOW so should resolve.
        List<String> source = Arrays.asList("pad", "pad", "pad", "pad", "X", "Y", "pad", "pad");
        UnifiedDiffPatch patch = UnifiedDiffParser.parse("x.patch", """
                --- a/x
                +++ b/x
                @@ -3,2 +3,1 @@
                -X
                 Y
                """);
        List<String> out = UnifiedDiffApplier.apply(source, patch);
        // Removed X at original index 4 (0-based), so length = 7.
        assertEquals(7, out.size());
        assertEquals("Y", out.get(4));
    }

    @Test
    void neoForgeImplicitNewStartAppliesIdentically() {
        // Same patch as above but with the NeoForge `+_` placeholder.
        List<String> source = Arrays.asList("pad", "X", "Y", "pad");
        UnifiedDiffPatch patch = UnifiedDiffParser.parse("x.patch", """
                --- a/x
                +++ b/x
                @@ -2,2 +_,1 @@
                -X
                 Y
                """);
        List<String> out = UnifiedDiffApplier.apply(source, patch);
        assertEquals(List.of("pad", "Y", "pad"), out);
    }
}
