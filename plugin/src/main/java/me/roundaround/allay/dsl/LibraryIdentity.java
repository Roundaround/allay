package me.roundaround.allay.dsl;

/**
 * The Maven {@code group:id} prefix of the bundled library, plus every
 * derived name the bundling pipeline emits — Shadow relocation source,
 * generated {@code BundleInfo} FQN, asset namespace, bundle configuration
 * name, per-module artifact id (SPEC §4.1, §5.4, §5.7, §5.9).
 *
 * <p>This is a single source of truth so changing {@code library.coordinates}
 * propagates everywhere it should without searching for hardcoded strings.
 */
public record LibraryIdentity(String group, String id) {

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

    /** Name of the Gradle configuration Shadow consumes for the bundle. */
    public String bundleConfigurationName() {
        return id + "Bundle";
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

    /**
     * Per-module Maven artifact id — appended to {@link #group()} to form
     * the resolved coordinate. {@code perLoader=true} inserts a loader
     * segment for libraries with a per-loader axis (e.g. Trove's
     * {@code trove-fabric-core}, {@code trove-neoforge-core}).
     */
    public String moduleArtifactId(String moduleId, String loaderId, boolean perLoader) {
        if (moduleId == null || moduleId.isBlank()) {
            throw new IllegalArgumentException("Module id must be non-blank");
        }
        if (perLoader) {
            if (loaderId == null || loaderId.isBlank()) {
                throw new IllegalArgumentException(
                        "loaderId must be non-blank when perLoader=true");
            }
            return id + "-" + loaderId + "-" + moduleId;
        }
        return id + "-" + moduleId;
    }
}
