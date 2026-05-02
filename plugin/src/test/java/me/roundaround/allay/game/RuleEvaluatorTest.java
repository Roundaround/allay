package me.roundaround.allay.game;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleEvaluatorTest {

    private static final RuleEvaluator.OsInfo LINUX = new RuleEvaluator.OsInfo("linux", "x86_64");
    private static final RuleEvaluator.OsInfo MAC = new RuleEvaluator.OsInfo("osx", "x86_64");
    private static final RuleEvaluator.OsInfo WINDOWS = new RuleEvaluator.OsInfo("windows", "x86_64");

    @Test
    void noRulesAlwaysAllowed() {
        assertTrue(RuleEvaluator.isAllowed(null, LINUX));
        assertTrue(RuleEvaluator.isAllowed(List.of(), LINUX));
    }

    @Test
    void unconditionalAllowAllowsEveryPlatform() {
        List<VersionMetadata.Rule> rules = List.of(new VersionMetadata.Rule("allow", null));
        assertTrue(RuleEvaluator.isAllowed(rules, LINUX));
        assertTrue(RuleEvaluator.isAllowed(rules, MAC));
        assertTrue(RuleEvaluator.isAllowed(rules, WINDOWS));
    }

    @Test
    void allowOnSpecificOsDeniesOthers() {
        List<VersionMetadata.Rule> rules = List.of(
                new VersionMetadata.Rule("allow", new VersionMetadata.OsRule("osx", null, null))
        );
        assertTrue(RuleEvaluator.isAllowed(rules, MAC));
        assertFalse(RuleEvaluator.isAllowed(rules, LINUX));
    }

    @Test
    void allowAllThenDisallowOneOsExcludesThatOs() {
        List<VersionMetadata.Rule> rules = List.of(
                new VersionMetadata.Rule("allow", null),
                new VersionMetadata.Rule("disallow", new VersionMetadata.OsRule("osx", null, null))
        );
        assertTrue(RuleEvaluator.isAllowed(rules, LINUX));
        assertTrue(RuleEvaluator.isAllowed(rules, WINDOWS));
        assertFalse(RuleEvaluator.isAllowed(rules, MAC));
    }

    @Test
    void archMatchingNarrowsAllowedSet() {
        List<VersionMetadata.Rule> rules = List.of(
                new VersionMetadata.Rule("allow", new VersionMetadata.OsRule("linux", "aarch64", null))
        );
        assertTrue(RuleEvaluator.isAllowed(rules, new RuleEvaluator.OsInfo("linux", "aarch64")));
        assertFalse(RuleEvaluator.isAllowed(rules, new RuleEvaluator.OsInfo("linux", "x86_64")));
    }

    @Test
    void currentOsInfoNormalisesArchAndName() {
        // Smoke test — just verify the call doesn't throw and returns a sensible value.
        RuleEvaluator.OsInfo current = RuleEvaluator.OsInfo.current();
        assertTrue(List.of("linux", "osx", "windows").contains(current.name()),
                "Unexpected OS name: " + current.name());
    }
}
