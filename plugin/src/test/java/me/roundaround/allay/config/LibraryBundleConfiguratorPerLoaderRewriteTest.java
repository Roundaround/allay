package me.roundaround.allay.config;

import org.junit.jupiter.api.Test;

import static me.roundaround.allay.config.LibraryBundleConfigurator.computePerLoaderRewrite;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Direct test of {@link LibraryBundleConfigurator#computePerLoaderRewrite} —
 * the pure-function core of the perLoader dependency-substitution rule
 * (SPEC §4.1). Pulled out into a static helper so the rewrite logic
 * can be exercised without a Gradle project + a real
 * {@code DependencySubstitutions} pipeline.
 */
class LibraryBundleConfiguratorPerLoaderRewriteTest {

    private static final String LIB_GROUP = "me.roundaround";
    private static final String LIB_ID = "trove";

    @Test
    void rewritesUnPrefixedModuleToActiveLoaderForm() {
        // Consumer wrote `"libBundle"("me.roundaround:trove-config-gui")`;
        // the rule rewrites to the loader-axis variant.
        assertEquals("trove-fabric-config-gui",
                computePerLoaderRewrite(LIB_GROUP, "trove-config-gui", LIB_GROUP, LIB_ID, "fabric"));
        assertEquals("trove-neoforge-config-gui",
                computePerLoaderRewrite(LIB_GROUP, "trove-config-gui", LIB_GROUP, LIB_ID, "neoforge"));
    }

    @Test
    void rewritesShortModuleToo() {
        assertEquals("trove-fabric-core",
                computePerLoaderRewrite(LIB_GROUP, "trove-core", LIB_GROUP, LIB_ID, "fabric"));
    }

    @Test
    void noRewriteWhenAlreadyLoaderPrefixed() {
        // Idempotence: the rule fires once, never compounds. This matters
        // because the legacy modules.set() path pre-prefixes coords and
        // the substitution rule applies to ALL deps on the configuration.
        assertNull(computePerLoaderRewrite(LIB_GROUP, "trove-fabric-core", LIB_GROUP, LIB_ID, "fabric"));
        assertNull(computePerLoaderRewrite(LIB_GROUP, "trove-fabric-config-gui", LIB_GROUP, LIB_ID, "fabric"));
        assertNull(computePerLoaderRewrite(LIB_GROUP, "trove-neoforge-config", LIB_GROUP, LIB_ID, "neoforge"));
        assertNull(computePerLoaderRewrite(LIB_GROUP, "trove-forge-core", LIB_GROUP, LIB_ID, "forge"));
        assertNull(computePerLoaderRewrite(LIB_GROUP, "trove-quilt-core", LIB_GROUP, LIB_ID, "quilt"));
    }

    @Test
    void noRewriteForBomArtifact() {
        // The BOM is loader-agnostic — published as `{libId}-bom`, one
        // artifact across loaders. Excluding it from the rewrite is what
        // keeps the platform() dep that A2 added resolving correctly.
        assertNull(computePerLoaderRewrite(LIB_GROUP, "trove-bom", LIB_GROUP, LIB_ID, "fabric"));
        assertNull(computePerLoaderRewrite(LIB_GROUP, "trove-bom", LIB_GROUP, LIB_ID, "neoforge"));
    }

    @Test
    void noRewriteForDifferentGroup() {
        // Foreign groups (sponge-mixin, fabric-loader, etc.) are left alone.
        assertNull(computePerLoaderRewrite(
                "net.fabricmc", "fabric-loader", LIB_GROUP, LIB_ID, "fabric"));
        assertNull(computePerLoaderRewrite(
                "com.mojang", "anything", LIB_GROUP, LIB_ID, "fabric"));
    }

    @Test
    void noRewriteForSameGroupButDifferentLibId() {
        // Trove and samplelib share the me.roundaround group; the rule
        // must not rewrite a samplelib-* dep when the library_id is trove.
        assertNull(computePerLoaderRewrite(
                LIB_GROUP, "samplelib-core", LIB_GROUP, LIB_ID, "fabric"));
    }

    @Test
    void noRewriteWhenModuleEqualsLibIdItself() {
        // {libId} (no suffix) doesn't match the {libId}-{tail} prefix shape.
        assertNull(computePerLoaderRewrite(LIB_GROUP, "trove", LIB_GROUP, LIB_ID, "fabric"));
    }

    @Test
    void rewriteUnaffectedByVersionLessOrVersionedRequest() {
        // Caller-side test: the helper deals only with module names. The
        // configurator wraps version handling around the helper output.
        // This test exists to lock that the helper neither sees nor cares
        // about version strings.
        assertEquals("trove-fabric-config",
                computePerLoaderRewrite(LIB_GROUP, "trove-config", LIB_GROUP, LIB_ID, "fabric"));
    }

    @Test
    void worksForSamplelibIdToo() {
        // Verify the helper isn't accidentally trove-specific.
        assertEquals("samplelib-fabric-core",
                computePerLoaderRewrite("me.roundaround", "samplelib-core", "me.roundaround", "samplelib", "fabric"));
    }
}
