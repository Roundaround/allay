package me.roundaround.allay.loaderpatch;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UnifiedDiffParserTest {

    @Test
    void parsesStandardForgeHunkHeader() {
        String body = """
                --- a/net/minecraft/client/Foo.java
                +++ b/net/minecraft/client/Foo.java
                @@ -10,3 +10,4 @@
                 a
                -b
                +c
                +d
                 e
                """;
        UnifiedDiffPatch p = UnifiedDiffParser.parse("orig/Foo.java.patch", body);
        assertEquals("net/minecraft/client/Foo.java", p.targetPath());
        assertEquals(1, p.hunks().size());
        UnifiedDiffPatch.Hunk h = p.hunks().get(0);
        assertEquals(10, h.oldStart());
        assertEquals(3, h.oldCount());
        assertEquals(10, h.newStart());
        assertEquals(4, h.newCount());
    }

    @Test
    void parsesNeoForgeImplicitNewStart() {
        String body = """
                --- a/net/minecraft/client/Minecraft.java
                +++ b/net/minecraft/client/Minecraft.java
                @@ -268,2 +_,2 @@
                -old
                +new
                 ctx
                """;
        UnifiedDiffPatch p = UnifiedDiffParser.parse("orig/Minecraft.java.patch", body);
        UnifiedDiffPatch.Hunk h = p.hunks().get(0);
        assertEquals(268, h.oldStart());
        assertEquals(-1, h.newStart(), "implicit _ should map to sentinel -1");
        assertEquals(2, h.newCount());
    }

    @Test
    void parsesMultipleHunks() {
        String body = """
                --- a/x/Y.java
                +++ b/x/Y.java
                @@ -1,1 +1,1 @@
                -a
                +b
                @@ -10,1 +10,1 @@
                -c
                +d
                """;
        UnifiedDiffPatch p = UnifiedDiffParser.parse("x/Y.java.patch", body);
        assertEquals(2, p.hunks().size());
        assertEquals(1, p.hunks().get(0).oldStart());
        assertEquals(10, p.hunks().get(1).oldStart());
    }

    @Test
    void rejectsMissingHunkHeader() {
        String body = """
                --- a/x/Y.java
                +++ b/x/Y.java
                not a hunk header
                """;
        assertThrows(UnifiedDiffParser.PatchParseException.class,
                () -> UnifiedDiffParser.parse("x/Y.java.patch", body));
    }

    @Test
    void omittedCountDefaultsToOne() {
        String body = """
                --- a/x/Y.java
                +++ b/x/Y.java
                @@ -5 +5 @@
                -old
                +new
                """;
        UnifiedDiffPatch p = UnifiedDiffParser.parse("x/Y.java.patch", body);
        UnifiedDiffPatch.Hunk h = p.hunks().get(0);
        assertEquals(1, h.oldCount());
        assertEquals(1, h.newCount());
    }
}
