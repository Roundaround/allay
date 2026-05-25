package me.roundaround.allay.config;

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.BundledLibraryArtifact;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.library.GenerateBundleInfoTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.ConfigurationContainer;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.Jar;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Registers the {@code libBundle} configuration (SPEC §4.1) and wires the
 * Shadow JAR pipeline that consumes it. The configuration is always
 * registered — gating happens later (at task realization) based on whether
 * the consumer declared any deps on it.
 *
 * <p>Multi-library bundling: a consumer can put deps for any number of
 * libraries on {@code libBundle}. Per-library identity (the
 * {@code group:id} that drives relocation, asset namespace, generated
 * {@code BundleInfo} class FQN, mixin / lang / class-tweaker extraction)
 * is derived from each resolved artifact's {@link ModuleVersionIdentifier}
 * at task execution time — no project properties needed.
 */
public final class LibraryBundleConfigurator implements Configurator {

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public LibraryBundleConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        AllayExtension extension = project.getExtensions().getByType(AllayExtension.class);

        // Apply Shadow at apply-time (not in afterEvaluate) so the shadowJar
        // task is registered before the build script body runs. Build scripts
        // commonly reference shadowJar via tasks.named<ShadowJar>("shadowJar")
        // {...} for further customization; that lookup happens before
        // afterEvaluate fires.
        project.getPluginManager().apply("com.gradleup.shadow");

        // Always create libBundle + libBundleSources — no library_id gate.
        // Activation is implicit: if the consumer declared deps on libBundle,
        // bundling is active; if they didn't, the configuration resolves to
        // an empty file list and the Shadow task degrades to a plain JAR copy.
        registerBundleConfigurations(project);

        // generateBundleInfo always registered too — at execution time it
        // walks libBundle's resolved artifacts and emits one BundleInfo.java
        // per bundled library. Empty input = empty output (no-op).
        TaskProvider<GenerateBundleInfoTask> generateBundleInfo = project.getTasks().register(
                "generateBundleInfo", GenerateBundleInfoTask.class, task -> {
                    task.getGroupId().set(properties.groupId);
                    task.getModId().set(properties.modId);
                    task.getModVersion().set(properties.modVersion);
                    task.getMinecraftVersion().set(properties.minecraftVersion);
                    task.getFullVersion().set(properties.fullVersion());
                    task.getOutputDirectory().set(
                            project.getLayout().getBuildDirectory().dir("generated/sources/java/bundle-info"));
                    // Wire libBundle's resolved artifacts via a CC-friendly
                    // mapping — ResolvedArtifactResult is not directly
                    // serializable by the configuration cache, so we map each
                    // one to a vanilla BundledLibraryArtifact record (group,
                    // id, file) at task-input materialization time. Empty
                    // bundle → empty input → task emits nothing.
                    Configuration bundle = project.getConfigurations()
                            .getByName(LibraryIdentity.BUNDLE_CONFIGURATION_NAME);
                    task.getLibraryArtifacts().set(
                            bundle.getIncoming().getArtifacts().getResolvedArtifacts()
                                    .map(LibraryBundleConfigurator::toBundledArtifacts));
                    task.getLibraryBundleJars().from(bundle);
                });

        // Wire BundleInfo source dir into the main source set (always — when
        // no libraries are bundled, the dir is empty and harmless).
        wireBundleInfoIntoSourceSet(project, generateBundleInfo);

        // Register the shadowJar configuration action HERE (in apply, not
        // afterEvaluate) so consumer customizations via
        // tasks.named<ShadowJar>("shadowJar") { ... } run AFTER ours and win
        // on conflict.
        registerShadowJarConfigurationAction(project, extension);

        // Disable generateBundleInfo + shadowJar when this project IS the
        // library (libraryMode) — the library doesn't bundle itself.
        project.afterEvaluate(p -> {
            if (extension.isLibraryMode()) {
                generateBundleInfo.configure(t -> t.setEnabled(false));
                return;
            }
            // Hook shadowJar into assemble whenever bundling MIGHT be active
            // (any library_* dep declared). Cheap to check at afterEvaluate
            // since dependencies are declared by then.
            if (hasLibraryDeps(p)) {
                wireShadowJarOutputIntoAssemble(p);
            }
        });
    }

    /**
     * True when the consumer declared any dep on {@code libBundle}.
     * Reads {@code configuration.dependencies} (NOT
     * {@code resolvedConfiguration}) so the check stays at afterEvaluate
     * time without forcing dependency resolution.
     */
    public static boolean hasLibraryDeps(Project project) {
        return libraryDepCount(project) > 0;
    }

    /**
     * Count of declared deps on {@code libBundle}. {@code 0} when the
     * configuration doesn't exist (project hasn't applied Allay) or
     * exists but is empty. Same "read declarations, don't resolve"
     * discipline as {@link #hasLibraryDeps(Project)}.
     */
    public static int libraryDepCount(Project project) {
        Configuration bundle = project.getConfigurations()
                .findByName(LibraryIdentity.BUNDLE_CONFIGURATION_NAME);
        return bundle == null ? 0 : bundle.getDependencies().size();
    }

    /**
     * Register the shadowJar configuration action and the dependent jar/
     * assemble rewiring. State is read lazily inside each action body so
     * the user's final dependency declarations are visible.
     */
    private void registerShadowJarConfigurationAction(Project project, AllayExtension extension) {
        project.getTasks().named("shadowJar", ShadowJar.class, task -> {
            if (extension.isLibraryMode() || !hasLibraryDeps(project)) {
                task.setEnabled(false);
                // AL-049: clear the configurations Shadow shades from. Disabled
                // tasks STILL get their inputs walked when Gradle builds the
                // task graph — and Shadow's default input is
                // `configurations.runtimeClasspath`, which transitively pulls
                // in GameArtifactConfigurator's `p.files(launchClasspath)`
                // FileCollection. That FileCollection's Provider resolves by
                // reading `parseLaunchProfile`'s output manifest at config
                // time, which Gradle rejects with "Querying the mapped value
                // of … before task 'parseLaunchProfile' has completed".
                // Clearing the configurations leaves shadowJar with just the
                // (loader-agnostic) main source set output as its input,
                // which doesn't trip the launch-profile read. The task is
                // still in the graph but is a no-op skip at execution time.
                task.getConfigurations().set(List.of());
                return;
            }
            applyShadowJarConfiguration(project, task);
        });

        // Disable the standard jar when bundling is active — its output
        // would be redundant with shadowJar.
        project.getTasks().named("jar", Jar.class, task -> {
            if (!extension.isLibraryMode() && hasLibraryDeps(project)) {
                task.setEnabled(false);
            }
        });
    }

    private static void wireShadowJarOutputIntoAssemble(Project project) {
        project.getTasks().named("assemble").configure(task ->
                task.dependsOn(project.getTasks().named("shadowJar")));
    }

    /**
     * Eager step: create the {@code libBundle} and {@code libBundleSources}
     * configurations. Runs at plugin-apply time so the consumer's
     * {@code dependencies { "libBundle"(...) }} block in the build script
     * has a configuration to resolve against. The configurations start
     * empty; population comes entirely from the consumer's dep
     * declarations.
     */
    private static void registerBundleConfigurations(Project project) {
        ConfigurationContainer configurations = project.getConfigurations();

        String bundleName = LibraryIdentity.BUNDLE_CONFIGURATION_NAME;
        String sourcesName = LibraryIdentity.BUNDLE_SOURCES_CONFIGURATION_NAME;

        // transitive = true so consumer-declared single-module deps close
        // over each library's own inter-module graph (api() declarations
        // in each module's POM). Libraries MUST keep loader / game /
        // shared-mixin deps on compileOnly so they stay out of the POM.
        configurations.create(bundleName, c -> {
            c.setTransitive(true);
            c.setCanBeConsumed(false);
            c.setCanBeResolved(true);
            c.setDescription(
                    "Bundled libraries — declare deps with the standard "
                            + "Gradle syntax (\"libBundle\"(\"g:a:v\") "
                            + "and \"libBundle\"(platform(\"g:a-bom:v\")) "
                            + "for BOM-managed module deps). Allay applies "
                            + "Shadow relocation + asset path rewriting + "
                            + "lang/mixin/class-tweaker fold per library "
                            + "at JAR assembly time. Any number of "
                            + "libraries can share this configuration; "
                            + "identity is derived per-JAR from the resolved "
                            + "artifact's group:id at task time.");
        });

        configurations.create(sourcesName, c -> {
            c.setTransitive(false);
            c.setCanBeConsumed(false);
            c.setCanBeResolved(true);
            c.setDescription(
                    "Source JARs of the bundled libraries for IDE attach. "
                            + "NEVER added to a source set.");
        });

        // Wire libBundle into the consumer's compile and runtime classpaths
        // so consumer source that references library types compiles +
        // runClient sees the library JARs unshaded.
        configurations.named("compileClasspath", c -> c.extendsFrom(configurations.getByName(bundleName)));
        configurations.named("runtimeClasspath", c -> c.extendsFrom(configurations.getByName(bundleName)));
        configurations.named("testCompileClasspath", c -> c.extendsFrom(configurations.getByName(bundleName)));
        configurations.named("testRuntimeClasspath", c -> c.extendsFrom(configurations.getByName(bundleName)));
    }

    private static void wireBundleInfoIntoSourceSet(
            Project project, TaskProvider<GenerateBundleInfoTask> generateBundleInfo) {
        JavaPluginExtension java = project.getExtensions().getByType(JavaPluginExtension.class);
        SourceSet main = java.getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME);
        main.getJava().srcDir(generateBundleInfo);
    }

    /**
     * Configure {@code shadowJar} for the SPEC §5.9 contract. Per-library
     * relocations and asset path rewrites are added in a {@code doFirst}
     * that walks {@code libBundle}'s resolved artifacts at execution time
     * — the configure-time code below only sets up the structural pieces
     * (configuration source, manifest attribute, classifier, duplicate
     * strategy, merge service files).
     *
     * <p>Per-library identity derivation happens twice: once in the
     * doFirst (to populate Shadow's {@code relocate(...)} list, which
     * Shadow reads during its main copy action), and once in the
     * {@code doLast} (to walk asset paths + mixin configs + interface
     * injection sidecars and apply the textual rewrites Shadow doesn't
     * do).
     */
    private void applyShadowJarConfiguration(Project project, ShadowJar task) {
        String groupId = properties.groupId.get();
        String modId = properties.modId.get();
        String modManifestPath = activeLoader.modManifestPath();
        String allayVersion = AllayVersion.read();

        Configuration bundle = project.getConfigurations()
                .getByName(LibraryIdentity.BUNDLE_CONFIGURATION_NAME);

        // Source: libBundle (the binary library JARs) plus the consumer's
        // own compiled output (inherited via the Jar parent's main-source-set
        // CopySpec). Setting `getConfigurations()` triggers Shadow's
        // extract-and-merge dance — `from(bundle, ...)` would just copy the
        // JARs verbatim into the output without unpacking them.
        task.getConfigurations().set(List.of(bundle));

        // Path-conflicting library originals reach the merged tree later than
        // the consumer's own copies (registered first via the Jar CopySpec),
        // so EXCLUDE picks the consumer's copy and drops the library's.
        task.setDuplicatesStrategy(org.gradle.api.file.DuplicatesStrategy.EXCLUDE);

        task.getArchiveClassifier().set("");
        task.mergeServiceFiles();

        // LICENSE_{modId} — root LICENSE included with a per-consumer name so
        // bundling consumers aren't accidentally distributing under just the
        // library's name.
        task.from(new File(project.getRootDir(), "LICENSE"),
                copySpec -> copySpec.rename(name -> "LICENSE_" + modId));

        task.getManifest().getAttributes().put("Allay-Plugin-Version", allayVersion);

        // Forge discovers mixin configs exclusively from MANIFEST.MF's
        // MixinConfigs attribute (not from mods.toml [[mixins]]). Stamp
        // the attribute at execution time after populateModResources has
        // generated the prefixed config files.
        task.doFirst("stampMixinConfigsManifest", action -> {
            File resourcesDir = project.getExtensions()
                    .getByType(org.gradle.api.plugins.JavaPluginExtension.class)
                    .getSourceSets()
                    .getByName(org.gradle.api.tasks.SourceSet.MAIN_SOURCE_SET_NAME)
                    .getOutput().getResourcesDir();
            if (resourcesDir == null || !resourcesDir.isDirectory()) return;
            String[] configs = resourcesDir.list((dir, name) -> name.endsWith(".mixins.json"));
            if (configs != null && configs.length > 0) {
                java.util.Arrays.sort(configs);
                task.getManifest().getAttributes().put(
                        "MixinConfigs", String.join(",", configs));
            }
        });

        // Pre-compute per-library identity strings at config time via a
        // Provider chain. ResolvedArtifactResult instances aren't
        // CC-serializable, but mapping them to our BundledLibraryArtifact
        // record at task-input materialization is fine. The Provider is
        // captured by the doFirst / doLast closures below as
        // `identitiesProvider.get()`.
        org.gradle.api.provider.Provider<java.util.Set<BundledLibraryArtifact>> artifactsProvider =
                bundle.getIncoming().getArtifacts().getResolvedArtifacts()
                        .map(LibraryBundleConfigurator::toBundledArtifacts);
        // Predicate-based excludes that skip any library's *.mixins.json /
        // *.classtweaker filename — the consumer's renamed copies have
        // the `{modId}.` prefix and are kept. Static predicate, safe to
        // register at config time (no per-library identity needed).
        String mixinPrefix = modId + ".";
        task.exclude(element -> {
            String name = element.getRelativePath().getLastName();
            return name.endsWith(".mixins.json") && !name.startsWith(mixinPrefix);
        });
        task.exclude(element -> {
            String name = element.getRelativePath().getLastName();
            return name.endsWith(".classtweaker") && !name.startsWith(mixinPrefix);
        });

        // doFirst — walk per-library identities and add one Shadow
        // relocate(libGroup.libId, consumerGroup.consumerMod.libId) call
        // each, plus the library-asset-lang exclude. Shadow reads
        // relocations at execution time, so adding from doFirst (which
        // runs before the main copy action) is the right hook.
        task.doFirst("perLibraryRelocations", action -> {
            Collection<LibraryIdentity> identities = uniqueIdentities(artifactsProvider.get());
            for (LibraryIdentity identity : identities) {
                String original = identity.packagePrefix();
                String relocated = groupId + "." + modId + "." + identity.id();
                task.relocate(original, relocated);
                task.exclude("assets/" + identity.assetNamespace() + "/lang/**");
            }
        });

        // doLast — Shadow only relocates BYTECODE. JSON/TOML resources
        // (mixin configs, mod manifest, interface-injection sidecar) AND
        // asset paths (assets/{libNs}/* → assets/{modId}/*) need a separate
        // text-substitution + zip-filesystem pass.
        task.doLast("rewriteLibraryResources", action -> {
            Collection<LibraryIdentity> identities = uniqueIdentities(artifactsProvider.get());
            rewriteLibraryResources(
                    task.getArchiveFile().get().getAsFile(),
                    modManifestPath, groupId, modId, identities);
        });
    }

    /**
     * Deduplicate the per-JAR identities — multiple JARs from the same
     * library (e.g. {@code trove-fabric-core} + {@code trove-fabric-gui})
     * share one {@code group:id} prefix in the published artifact-name
     * scheme {@code {libId}-{loader}-{module}} or {@code {libId}-{module}},
     * but the relocation-namespace prefix is determined by the published
     * package layout — Trove publishes everything under
     * {@code me.roundaround.trove.*}, not under
     * {@code me.roundaround.trove-fabric-core.*}.
     *
     * <p>Heuristic: split the artifact id on {@code "-"} and take the first
     * segment as the "library short name" used in {@code packagePrefix}
     * ({@code {group}.{shortName}}) and {@code assetNamespace}
     * ({@code {shortName}}). Single-segment names ({@code com.example:foo})
     * use the full id. Multi-segment ({@code me.roundaround:trove-fabric-core})
     * collapse to {@code me.roundaround:trove}. This mirrors the Trove /
     * RoundaLib publishing convention.
     */
    public static Collection<LibraryIdentity> uniqueIdentities(Collection<BundledLibraryArtifact> artifacts) {
        // LinkedHashMap to keep declaration order — deterministic Shadow
        // relocation order, so build outputs are byte-stable when the dep
        // set is byte-stable.
        Map<String, LibraryIdentity> identities = new LinkedHashMap<>();
        for (BundledLibraryArtifact artifact : artifacts) {
            LibraryIdentity identity = artifact.identity();
            String key = identity.group() + ":" + identity.id();
            identities.putIfAbsent(key, identity);
        }
        return identities.values();
    }

    /**
     * Map Gradle's CC-incompatible {@link org.gradle.api.artifacts.result.ResolvedArtifactResult}
     * set to {@link BundledLibraryArtifact} records — the CC-friendly
     * snapshot the per-library extractors actually need. File / project
     * dependencies (no {@link ModuleComponentIdentifier}) are filtered
     * out: they can't be associated with a library group:id.
     */
    public static java.util.Set<BundledLibraryArtifact> toBundledArtifacts(
            java.util.Set<org.gradle.api.artifacts.result.ResolvedArtifactResult> resolved) {
        java.util.Set<BundledLibraryArtifact> out = new java.util.LinkedHashSet<>();
        for (var artifact : resolved) {
            if (!(artifact.getId().getComponentIdentifier() instanceof ModuleComponentIdentifier mci)) {
                continue;
            }
            out.add(new BundledLibraryArtifact(mci.getGroup(), mci.getModule(), artifact.getFile()));
        }
        return out;
    }

    /**
     * Collapse {@code trove-fabric-core} → {@code trove}, {@code samplelib-bom}
     * → {@code samplelib}, {@code samplelib} → {@code samplelib}. The first
     * dash-delimited segment of the artifact id is the library's "short
     * name" — the same string the library uses as its asset namespace and
     * the second half of its package prefix ({@code {group}.{shortName}}).
     */
    public static String collapseToLibraryShortName(String artifactId) {
        int firstDash = artifactId.indexOf('-');
        return firstDash < 0 ? artifactId : artifactId.substring(0, firstDash);
    }

    /**
     * Open the assembled JAR as a zip filesystem and apply textual /
     * filesystem rewrites Shadow doesn't do natively. For each bundled
     * library:
     *
     * <ul>
     *   <li>{@code assets/{libNamespace}/*} → {@code assets/{modId}/*}
     *       (move, not copy — Shadow's relocate(...) already wrote the
     *       bytecode references).</li>
     *   <li>Every remaining {@code *.mixins.json} at root + the consumer's
     *       mod manifest + the optional {@code META-INF/interface_injections.json}
     *       sidecar: rewrite both dotted ({@code libGroup.libId} →
     *       {@code consumerGroup.consumerMod.libId}) and slashed forms.</li>
     * </ul>
     *
     * <p>The dotted form catches mixin {@code package} fields + TOML
     * {@code [[mods]]} keys; the slashed form catches Fabric's
     * {@code custom.loom:injected_interfaces} target / interface FQNs +
     * NeoForge's sidecar JSON (per the AL-018 contract).
     *
     * <p>Package-private so the unit test can drive it against a fixture
     * JAR without spinning up Gradle's TestKit.
     */
    static void rewriteLibraryResources(
            File jarFile,
            String modManifestPath,
            String consumerGroupId,
            String consumerModId,
            Collection<LibraryIdentity> identities) {
        URI jarUri = URI.create("jar:" + jarFile.toURI());
        try (FileSystem fs = FileSystems.newFileSystem(jarUri, Map.of())) {
            // Move per-library asset roots to the consumer's namespace.
            for (LibraryIdentity identity : identities) {
                String libNamespace = identity.assetNamespace();
                Path libAssetsRoot = fs.getPath("/assets/" + libNamespace);
                if (!Files.isDirectory(libAssetsRoot)) {
                    continue;
                }
                Path modAssetsRoot = fs.getPath("/assets/" + consumerModId);
                Files.createDirectories(modAssetsRoot);
                moveDirectoryContentsMerging(libAssetsRoot, modAssetsRoot);
            }

            // Apply package-prefix textual rewrites to mixin configs + mod
            // manifest + interface-injection sidecar, once per library.
            for (LibraryIdentity identity : identities) {
                String originalPackage = identity.packagePrefix();
                String relocatedPackage = consumerGroupId + "." + consumerModId + "." + identity.id();
                try (Stream<Path> entries = Files.list(fs.getPath("/"))) {
                    entries.filter(p -> p.getFileName().toString().endsWith(".mixins.json"))
                            .forEach(p -> rewriteFileContent(p, originalPackage, relocatedPackage));
                }
                Path manifest = fs.getPath("/" + modManifestPath);
                if (Files.exists(manifest)) {
                    rewriteFileContent(manifest, originalPackage, relocatedPackage);
                }
                Path injectionsSidecar = fs.getPath("/META-INF/interface_injections.json");
                if (Files.exists(injectionsSidecar)) {
                    rewriteFileContent(injectionsSidecar, originalPackage, relocatedPackage);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to rewrite library resources in shadow JAR", e);
        }
    }

    /**
     * Recursively move {@code source}'s contents into {@code target},
     * merging directory trees and overwriting at file collisions. Source
     * directories are deleted as they empty; the source root itself is
     * deleted at the end. Files that already exist at the target path
     * are NOT overwritten — preserves the consumer's own assets at the
     * same path (matches the {@link org.gradle.api.file.DuplicatesStrategy#EXCLUDE}
     * behavior already applied during Shadow's main copy action).
     */
    private static void moveDirectoryContentsMerging(Path source, Path target) throws IOException {
        // Walk into a list first — modifying the tree during a stream walk
        // throws ClosedFileSystemException on some filesystems.
        List<Path> entries;
        try (Stream<Path> walk = Files.walk(source)) {
            entries = walk.skip(1).toList();
        }
        for (Path entry : entries) {
            Path rel = source.relativize(entry);
            Path dest = target.resolve(rel.toString());
            if (Files.isDirectory(entry)) {
                Files.createDirectories(dest);
            } else {
                Files.createDirectories(dest.getParent());
                if (!Files.exists(dest)) {
                    Files.move(entry, dest);
                }
            }
        }
        // Cleanup empties + the source root in reverse depth order.
        List<Path> reverse = new ArrayList<>(entries);
        java.util.Collections.reverse(reverse);
        for (Path entry : reverse) {
            try {
                Files.deleteIfExists(entry);
            } catch (java.nio.file.DirectoryNotEmptyException ignored) {
                // Another library's assets may still be merged here; leave
                // the directory in place. Empty directories at the end are
                // harmless inside a JAR.
            }
        }
        try {
            Files.deleteIfExists(source);
        } catch (java.nio.file.DirectoryNotEmptyException ignored) {
        }
    }

    /**
     * Apply both the dotted-form package rewrite (mixin configs, TOML
     * manifests) AND the slashed-form rewrite (Fabric
     * {@code loom:injected_interfaces}, TOML
     * {@code interface_injections.json} sidecar). Idempotent — if the
     * file doesn't contain the original prefix, the write is skipped.
     */
    private static void rewriteFileContent(Path path, String original, String relocated) {
        try {
            String content = Files.readString(path, StandardCharsets.UTF_8);
            String originalSlashed = original.replace('.', '/');
            String relocatedSlashed = relocated.replace('.', '/');
            String rewritten = content
                    .replace(original, relocated)
                    .replace(originalSlashed, relocatedSlashed);
            if (!rewritten.equals(content)) {
                Files.writeString(path, rewritten, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to rewrite content in " + path, e);
        }
    }
}
