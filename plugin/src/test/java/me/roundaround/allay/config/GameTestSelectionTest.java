package me.roundaround.allay.config;

import org.gradle.api.tasks.VerificationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static me.roundaround.allay.config.GameTestConfigurator.failIfNoTests;
import static me.roundaround.allay.config.GameTestConfigurator.matches;
import static me.roundaround.allay.config.GameTestConfigurator.selectTests;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for the build-side game-test selection logic
 * ({@link GameTestConfigurator#selectTests} / {@link GameTestConfigurator#matches}):
 * the {@code @Only} / {@code @Disabled} precedence and the
 * {@code -Pallay.gametest.tests} pattern matching. Kept off the live launch path —
 * this is the pure resolution the {@code GameTestJvmArgs} provider feeds into
 * {@code -Dtrove.gametest.tests}.
 */
class GameTestSelectionTest {

    private static final String FIRE = "com.example.FireTest";
    private static final String FALL = "com.example.FallTest";
    private static final String SMOKE = "com.example.gui.SmokeTest";
    private static final List<String> ALL = List.of(FIRE, FALL, SMOKE);

    // ----- selectTests: no -P filter, in-source marker precedence -----

    @Test
    void noFilterNoMarkersRunsEverythingInScanOrder() {
        assertEquals(ALL, selectTests(ALL, List.of(), List.of(), ""));
    }

    @Test
    void nullFilterTreatedAsAbsent() {
        assertEquals(ALL, selectTests(ALL, List.of(), List.of(), null));
    }

    @Test
    void blankFilterFallsBackToMarkers() {
        // A whitespace-only -P value is "no filter", so @Disabled still applies.
        assertEquals(List.of(FIRE, SMOKE), selectTests(ALL, List.of(), List.of(FALL), "   "));
    }

    @Test
    void disabledIsDropped() {
        assertEquals(List.of(FIRE, SMOKE), selectTests(ALL, List.of(), List.of(FALL), ""));
    }

    @Test
    void onlyRestrictsToFocusedPreservingScanOrder() {
        // @Only on SMOKE + FIRE → run just those two, in ALL's order (not the
        // order the only-list happens to list them in).
        assertEquals(List.of(FIRE, SMOKE), selectTests(ALL, List.of(SMOKE, FIRE), List.of(), ""));
    }

    @Test
    void disabledWinsOverOnlyOnTheSameClass() {
        // FIRE is both @Only and @Disabled → @Disabled wins; only SMOKE runs.
        assertEquals(List.of(SMOKE), selectTests(ALL, List.of(FIRE, SMOKE), List.of(FIRE), ""));
    }

    @Test
    void onlyOnTheOtherSideDoesNotFocusThisSide() {
        // The @Only class isn't in this side's list (e.g. a server-side @Only
        // while resolving the client side) → no focus, just the normal run.
        assertEquals(ALL, selectTests(ALL, List.of("com.other.ServerOnlyTest"), List.of(), ""));
    }

    // ----- selectTests: -P filter overrides the markers -----

    @Test
    void filterBySimpleNameSelectsThatTest() {
        assertEquals(List.of(FIRE), selectTests(ALL, List.of(), List.of(), "FireTest"));
    }

    @Test
    void filterByFullyQualifiedName() {
        assertEquals(List.of(SMOKE), selectTests(ALL, List.of(), List.of(), SMOKE));
    }

    @Test
    void filterOverridesDisabledAndOnly() {
        // FIRE is @Disabled and SMOKE is @Only, but an explicit -P naming FIRE
        // runs FIRE anyway and nothing else — the CLI is the override of last resort.
        assertEquals(List.of(FIRE), selectTests(ALL, List.of(SMOKE), List.of(FIRE), "FireTest"));
    }

    @Test
    void filterAcceptsCommaSeparatedPatternsAndTrimsThem() {
        assertEquals(List.of(FIRE, FALL), selectTests(ALL, List.of(), List.of(), "FireTest, FallTest"));
    }

    @Test
    void filterSupportsGlob() {
        assertEquals(List.of(FIRE, FALL), selectTests(ALL, List.of(), List.of(), "Fi*,Fa*"));
    }

    @Test
    void filterMatchingNothingYieldsEmpty() {
        assertTrue(selectTests(ALL, List.of(), List.of(), "NoSuchTest").isEmpty());
    }

    // ----- matches: pattern semantics -----

    @Test
    void matchesSimpleNameAndFqnExactlyButNotSubstringOrCase() {
        assertTrue(matches(FIRE, "FireTest"));
        assertTrue(matches(FIRE, FIRE));
        assertFalse(matches(FIRE, "Fire"), "not a substring match");
        assertFalse(matches(FIRE, "firetest"), "case-sensitive");
    }

    @Test
    void matchesGlobAgainstSimpleNameOrFqn() {
        assertTrue(matches(FIRE, "Fire*"));
        assertTrue(matches(FIRE, "*Test"));
        assertTrue(matches(SMOKE, "com.example.gui.*"));
        assertTrue(matches(FIRE, "Fire????"), "? = exactly one char; \"Test\" is 4");
        assertFalse(matches(FIRE, "Fire???"), "3 chars != \"Test\"");
    }

    @Test
    void globDotIsTreatedLiterally() {
        // '*' then literal package dots — matches the FQN's dots, proving the
        // translated '.' is a literal, not a regex any-char.
        assertTrue(matches(SMOKE, "*.gui.SmokeTest"));
        assertFalse(matches(SMOKE, "*XguiXSmokeTest"));
    }

    // ----- failIfNoTests: fail fast before launching a do-nothing run -----

    @Test
    void failsFastWhenNoServerTests(@TempDir Path dir) throws Exception {
        File scan = writeScan(dir, "{\"serverGameTests\":[]}");
        VerificationException ex = assertThrows(VerificationException.class,
                () -> failIfNoTests("runServerGameTests", "server", scan, "serverGameTests", ""));
        assertTrue(ex.getMessage().contains("@ServerGameTest"), ex.getMessage());
    }

    @Test
    void failsFastWhenNoClientTests(@TempDir Path dir) throws Exception {
        File scan = writeScan(dir, "{\"clientGameTests\":[]}");
        VerificationException ex = assertThrows(VerificationException.class,
                () -> failIfNoTests("runClientGameTests", "client", scan, "clientGameTests", ""));
        assertTrue(ex.getMessage().contains("@ClientGameTest"), ex.getMessage());
    }

    @Test
    void doesNotFailWhenTestsPresent(@TempDir Path dir) throws Exception {
        File scan = writeScan(dir, "{\"serverGameTests\":[\"com.x.FooServerTest\"]}");
        assertDoesNotThrow(() -> failIfNoTests("runServerGameTests", "server", scan, "serverGameTests", ""));
    }

    @Test
    void failsFastWhenFilterMatchesNothing(@TempDir Path dir) throws Exception {
        File scan = writeScan(dir, "{\"clientGameTests\":[\"com.x.FooTest\"]}");
        VerificationException ex = assertThrows(VerificationException.class,
                () -> failIfNoTests("runClientGameTests", "client", scan, "clientGameTests", "NoSuchTest"));
        assertTrue(ex.getMessage().contains("matched none"), ex.getMessage());
    }

    private static File writeScan(Path dir, String json) throws Exception {
        File scan = dir.resolve("tests.json").toFile();
        Files.writeString(scan.toPath(), json);
        return scan;
    }
}
