package me.roundaround.allay.dsl;

/**
 * The Maven {@code group:id} prefix of the bundled library, plus every
 * derived name the bundling pipeline emits — Shadow relocation source,
 * generated {@code BundleInfo} FQN, asset namespace, per-module artifact
 * id (SPEC §4.0, §5.4, §5.7, §5.9).
 *
 * <p>This is a single source of truth so changing {@code library_id}
 * propagates everywhere it should without searching for hardcoded strings.
 *
 * <p>AL-002: the bundle Gradle configuration is a fixed literal
 * ({@link #BUNDLE_CONFIGURATION_NAME}) rather than a {@code {libId}Bundle}
 * derivation — exposed as a constant so build scripts can spell out
 * {@code "libBundle"("…")} without needing to know the library's id, and
 * so a future multi-library bundling story doesn't need to invent a new
 * configuration name per library.
 */
public record LibraryIdentity(String group, String id) {

    /**
     * Fixed name of the Gradle configuration Shadow consumes for the
     * bundled library (AL-002). Was {@code {libId}Bundle} historically;
     * the {@code "trove" → "troveBundle"} derivation tied the configuration
     * name to a single library identity, which made multi-library
     * bundling awkward and the build-script ergonomics depend on knowing
     * the library's id. The literal {@code "libBundle"} works for any
     * library {@code library_id} the consumer points at.
     */
    public static final String BUNDLE_CONFIGURATION_NAME = "libBundle";

    /**
     * Fixed name of the sources-classifier sibling configuration
     * ({@code libBundle} + {@code Sources}). IDE source attach reads
     * from this; nothing else does.
     */
    public static final String BUNDLE_SOURCES_CONFIGURATION_NAME = BUNDLE_CONFIGURATION_NAME + "Sources";

    /**
     * Parse a {@code "group:id"} string. Rejects null/blank, missing colon,
     * leading/trailing colon, or extra colons (the input is the published
     * prefix, not a full Maven coordinate with version).
     */
    public static LibraryIdentity parse(String coordinates) {
        if (coordinates == null || coordinates.isBlank()) {
            throw new IllegalArgumentException(
                    "Library coordinates must be non-blank 'group:id', got: " + coordinates);
        }
        int colon = coordinates.indexOf(':');
        if (colon <= 0 || colon != coordinates.lastIndexOf(':') || colon == coordinates.length() - 1) {
            throw new IllegalArgumentException(
                    "Library coordinates must be 'group:id' with exactly one ':', got: '" + coordinates + "'");
        }
        return new LibraryIdentity(coordinates.substring(0, colon), coordinates.substring(colon + 1));
    }

    /** Public package prefix the library publishes its types under. */
    public String packagePrefix() {
        return group + "." + id;
    }

    /** Fully-qualified class name of the generated consumer-info contract. */
    public String bundleInfoClass() {
        return packagePrefix() + ".gen.BundleInfo";
    }

    /** Asset namespace under which the library publishes resources. */
    public String assetNamespace() {
        return id;
    }

    /**
     * BOM artifact coordinate the library publishes alongside its module
     * artifacts ({@code {group}:{libId}-bom:{version}+{minecraftVersion}}).
     * Allay adds this as a {@code platform(...)} dep on
     * {@code {libId}Bundle} so consumer per-module deps stay version-less
     * (SPEC §4.1, §5.4). The BOM is a POM-only artifact whose
     * {@code <dependencyManagement>} pins every {@code (loader, module)}
     * pair at the same release version.
     */
    public String bomCoordinate(String version, String minecraftVersion) {
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException(
                    "BOM coordinate requires a non-blank library version, got: '" + version + "'");
        }
        if (minecraftVersion == null || minecraftVersion.isBlank()) {
            throw new IllegalArgumentException(
                    "BOM coordinate requires a non-blank minecraft version, got: '" + minecraftVersion + "'");
        }
        return group + ":" + id + "-bom:" + version + "+" + minecraftVersion;
    }
}
