package me.roundaround.allay.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit test for {@link RunConfigConfigurator#artifactBaseName} — the
 * version-stripping used by the Fabric run-classpath dedup. The dedup
 * suppresses runtimeClasspath jars whose base name matches a jar the
 * production loader install dir already provides. Matching must ignore
 * the version segment so a transitive upgrade (e.g. ModMenu dragging in
 * {@code fabric-loader-0.19.2} while the install ships
 * {@code fabric-loader-0.18.5}) is still recognized as the same artifact;
 * otherwise both land on the classpath and fabric-loader's startup
 * tripwire fails with "duplicate fabric loader classes found on classpath".
 */
class ArtifactBaseNameTest {
  @Test
  void stripsSimpleSemverVersion() {
    assertEquals("fabric-loader", RunConfigConfigurator.artifactBaseName("fabric-loader-0.18.5.jar"));
  }

  @Test
  void differentVersionsOfSameArtifactCollapseToSameBaseName() {
    // The exact case that broke: install ships 0.18.5, ModMenu drags in 0.19.2.
    assertEquals(
        RunConfigConfigurator.artifactBaseName("fabric-loader-0.18.5.jar"),
        RunConfigConfigurator.artifactBaseName("fabric-loader-0.19.2.jar"));
  }

  @Test
  void keepsHyphenatedArtifactIdSegments() {
    assertEquals("asm-tree", RunConfigConfigurator.artifactBaseName("asm-tree-9.9.jar"));
    assertEquals("asm-analysis", RunConfigConfigurator.artifactBaseName("asm-analysis-9.9.jar"));
  }

  @Test
  void handlesPlusSuffixedFabricVersions() {
    // sponge-mixin uses a `+`-suffixed version; it still starts with a digit.
    assertEquals(
        "sponge-mixin",
        RunConfigConfigurator.artifactBaseName("sponge-mixin-0.17.0+mixin.0.8.7.jar"));
  }

  @Test
  void singleSegmentArtifactId() {
    assertEquals("asm", RunConfigConfigurator.artifactBaseName("asm-9.9.jar"));
  }

  @Test
  void noVersionLeavesNameUntouched() {
    assertEquals("intermediary", RunConfigConfigurator.artifactBaseName("intermediary.jar"));
  }

  @Test
  void toleratesTrailingHyphenWithoutOutOfBounds() {
    // Defensive: a name ending in '-' must not blow up the i+1 lookahead.
    assertEquals("weird-", RunConfigConfigurator.artifactBaseName("weird-.jar"));
  }
}
