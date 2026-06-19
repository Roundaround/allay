package me.roundaround.allay.config;

import org.gradle.api.logging.Logging;
import org.gradle.api.tasks.VerificationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import me.roundaround.allay.config.GameTestConfigurator.TestOutcome;

import static me.roundaround.allay.config.GameTestConfigurator.failBuildIfNeeded;
import static me.roundaround.allay.config.GameTestConfigurator.logSummary;
import static me.roundaround.allay.config.GameTestConfigurator.readOutcomes;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for the build-side {@code runClientGameTests} end-of-run overview:
 * parsing trove-gametest's JUnit-XML report into {@link TestOutcome}s
 * ({@link GameTestConfigurator#readOutcomes}) and deriving the build's pass/fail
 * from the parsed outcomes + the client exit code
 * ({@link GameTestConfigurator#failBuildIfNeeded}). The XML shape mirrors what
 * {@code trove.gametest.TestReport} writes: a {@code <testsuite>} of
 * {@code <testcase name=FQN time=seconds>} with a {@code <failure message=…>}
 * child on red tests.
 */
class GameTestSummaryTest {

    private static final String SUITE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="trove.gametest.client" tests="3" failures="1" time="3.610">
              <testcase name="com.example.FireTest" classname="trove.gametest.client" time="1.500"/>
              <testcase name="com.example.gui.SmokeTest" classname="trove.gametest.client" time="2.100">
                <failure message="java.lang.AssertionError: expected 5 but was 3">java.lang.AssertionError: expected 5 but was 3
            \tat com.example.gui.SmokeTest.run(SmokeTest.java:42)</failure>
              </testcase>
              <testcase name="com.example.IceTest" classname="trove.gametest.client" time="0.010"/>
            </testsuite>
            """;

    private static void writeReport(Path dir, String name, String xml) throws Exception {
        Files.writeString(dir.resolve(name), xml);
    }

    // ----- readOutcomes -----

    @Test
    void parsesEachTestcaseInDocumentOrderWithPassFailAndDuration(@TempDir Path dir) throws Exception {
        writeReport(dir, "TEST-trove.gametest.client.xml", SUITE);

        List<TestOutcome> outcomes = readOutcomes(dir.toFile(), Logging.getLogger("test"));

        assertEquals(3, outcomes.size());
        assertEquals(List.of("com.example.FireTest", "com.example.gui.SmokeTest", "com.example.IceTest"),
                outcomes.stream().map(TestOutcome::name).toList());

        assertTrue(outcomes.get(0).passed());
        assertEquals(1.5, outcomes.get(0).seconds(), 1e-9);
        assertNull(outcomes.get(0).failureMessage());

        assertFalse(outcomes.get(1).passed());
        assertEquals("java.lang.AssertionError: expected 5 but was 3", outcomes.get(1).failureMessage());

        assertTrue(outcomes.get(2).passed());
    }

    @Test
    void onlyReadsTestPrefixedXmlAndSortsAcrossReports(@TempDir Path dir) throws Exception {
        // A non-TEST file and a non-xml file are ignored; two TEST-*.xml are
        // aggregated in filename (suite) order.
        writeReport(dir, "TEST-b.xml",
                "<testsuite name=\"b\"><testcase name=\"com.b.Two\" time=\"0.2\"/></testsuite>");
        writeReport(dir, "TEST-a.xml",
                "<testsuite name=\"a\"><testcase name=\"com.a.One\" time=\"0.1\"/></testsuite>");
        writeReport(dir, "notes.txt", "ignore me");
        writeReport(dir, "summary.xml", "<testsuite><testcase name=\"com.x.Skip\"/></testsuite>");

        List<TestOutcome> outcomes = readOutcomes(dir.toFile(), Logging.getLogger("test"));

        assertEquals(List.of("com.a.One", "com.b.Two"),
                outcomes.stream().map(TestOutcome::name).toList());
    }

    @Test
    void missingDirOrNoReportsYieldsEmpty(@TempDir Path dir) {
        assertTrue(readOutcomes(new File(dir.toFile(), "does-not-exist"), Logging.getLogger("test")).isEmpty());
        assertTrue(readOutcomes(dir.toFile(), Logging.getLogger("test")).isEmpty());
    }

    @Test
    void unparseableReportIsSkippedNotFatal(@TempDir Path dir) throws Exception {
        writeReport(dir, "TEST-broken.xml", "<testsuite><not-closed>");
        writeReport(dir, "TEST-ok.xml",
                "<testsuite name=\"ok\"><testcase name=\"com.ok.Test\" time=\"0.5\"/></testsuite>");

        List<TestOutcome> outcomes = readOutcomes(dir.toFile(), Logging.getLogger("test"));

        assertEquals(List.of("com.ok.Test"), outcomes.stream().map(TestOutcome::name).toList());
    }

    @Test
    void logSummaryHandlesMixedAndEmptyRunsWithoutThrowing(@TempDir Path dir) throws Exception {
        writeReport(dir, "TEST-trove.gametest.client.xml", SUITE);
        List<TestOutcome> outcomes = readOutcomes(dir.toFile(), Logging.getLogger("test"));
        assertDoesNotThrow(() -> logSummary(Logging.getLogger("test"), "runClientGameTests", "client", outcomes));
        assertDoesNotThrow(() -> logSummary(Logging.getLogger("test"), "runClientGameTests", "client", List.of()));
    }

    // ----- failBuildIfNeeded: the three failure shapes + the clean pass -----

    private static final TestOutcome PASS = new TestOutcome("com.a.Pass", 0.1, true, null);
    private static final TestOutcome FAIL = new TestOutcome("com.a.Fail", 0.1, false, "boom");

    @Test
    void cleanRunDoesNotFail() {
        assertDoesNotThrow(() -> failBuildIfNeeded("runClientGameTests", "client", List.of(PASS, PASS), 0));
    }

    @Test
    void emptyReportFailsEvenOnCleanExit() {
        // With fail-fast ruling out a zero-test scan, a launched run that produced
        // no report means the harness never ran (e.g. the server failed to boot) —
        // a failure, not a trivial pass, even on a clean exit.
        VerificationException ex = assertThrows(VerificationException.class,
                () -> failBuildIfNeeded("runClientGameTests", "client", List.of(), 0));
        assertTrue(ex.getMessage().contains("no test results"), ex.getMessage());
    }

    @Test
    void noReportPlusNonZeroExitFailsAsACrash() {
        VerificationException ex = assertThrows(VerificationException.class,
                () -> failBuildIfNeeded("runClientGameTests", "client", List.of(), 1));
        assertTrue(ex.getMessage().contains("no test results"), ex.getMessage());
    }

    @Test
    void failedTestsFailWithCountRegardlessOfExitCode() {
        // trove-gametest halts non-zero on a red test, but even if the report were
        // there with a zero exit, a failed test must still fail the build.
        VerificationException ex = assertThrows(VerificationException.class,
                () -> failBuildIfNeeded("runClientGameTests", "client", List.of(PASS, FAIL), 0));
        assertTrue(ex.getMessage().contains("1 of 2"), ex.getMessage());
    }

    @Test
    void allGreenButNonZeroExitFailsAsPostRun() {
        VerificationException ex = assertThrows(VerificationException.class,
                () -> failBuildIfNeeded("runClientGameTests", "client", List.of(PASS, PASS), 1));
        assertTrue(ex.getMessage().contains("post-test/shutdown"), ex.getMessage());
    }

    @Test
    void serverModeWordsTheFailureAsServer() {
        VerificationException ex = assertThrows(VerificationException.class,
                () -> failBuildIfNeeded("runServerGameTests", "server", List.of(PASS, FAIL), 1));
        assertTrue(ex.getMessage().contains("server game test"), ex.getMessage());
    }
}
