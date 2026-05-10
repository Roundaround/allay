package me.roundaround.allay.config;

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar;
import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.AllayVersion;
import me.roundaround.allay.dsl.AllayExtension;
import me.roundaround.allay.dsl.LibraryExtension;
import me.roundaround.allay.dsl.LibraryIdentity;
import me.roundaround.allay.library.GenerateBundleInfoTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.ConfigurationContainer;
import org.gradle.api.artifacts.component.ComponentSelector;
import org.gradle.api.artifacts.component.ModuleComponentSelector;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.plugins.JavaPlugin;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Registers the library bundle configurations (SPEC §5.4 step 1).
 *
 * <p>For an opted-in library (non-blank {@code version} + non-empty
 * {@code modules} on {@link LibraryExtension}), this configurator creates:
 *
 * <ul>
 *   <li>{@code {libId}Bundle} — the binary-JAR feed Shadow consumes.
 *       Non-transitive (the library's own module graph closure was already
 *       computed by {@link LibraryExtension#expandedModuleIds()}; pulling
 *       transitives would drag in the library's own dependencies, which
 *       are owned by the consumer's normal {@code implementation}
 *       configuration).</li>
 *   <li>{@code {libId}BundleSources} — the {@code :sources}-classifier
 *       sibling, kept on a separate configuration so the IDE can attach
 *       sources without ever leaking the source files into a source set
 *       (SPEC §5.4: "library is never extracted into the consumer's
 *       source set").</li>
 * </ul>
 *
 * <p>Both configurations are non-visible — they're internal plumbing the
 * Shadow JAR pipeline reads from, not something the consumer should depend
 * on directly. Per-module dependencies are added via
 * {@link LibraryExtension#resolvedArtifactIds(String)}, which folds in the
 * {@code perLoader} flag and the transitive module-dep expansion.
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
        // afterEvaluate fires. The task is later disabled in afterEvaluate
        // when bundling isn't active. The plugin classpath cost is the
        // already-bundled Shadow library — no additional consumer classpath
        // bloat (same rationale as Phase 10's always-registered variantJars).
        project.getPluginManager().apply("com.gradleup.shadow");

        // Library identity comes from the `library_id` project property
        // (SPEC §3.2) — the {libId}Bundle Gradle configuration must exist
        // by the time the consumer's `dependencies { … }` block runs, so
        // we resolve identity here at apply time. When the property is
        // absent, this project isn't a library consumer and the bundle
        // configurations + generateBundleInfo task are still registered
        // (so build scripts can reference them) but stay empty / disabled.
        LibraryIdentity identity = parseIdentity(properties.libraryId.getOrNull());

        // Register generateBundleInfo at apply time so build scripts and other
        // configurators can reference it via tasks.named at config time. The
        // task is disabled in afterEvaluate when the library isn't active.
        // (Same lesson as Phase 10's VariantsConfigurator: registering inside
        // afterEvaluate means tasks.named<...>("generateBundleInfo") fails
        // for build scripts that try to look it up.)
        TaskProvider<GenerateBundleInfoTask> generateBundleInfo = project.getTasks().register(
                "generateBundleInfo", GenerateBundleInfoTask.class, task -> {
                    task.getGroupId().set(properties.groupId);
                    task.getModId().set(properties.modId);
                    task.getModVersion().set(properties.modVersion);
                    task.getMinecraftVersion().set(properties.minecraftVersion);
                    task.getFullVersion().set(properties.fullVersion());
                    // BundleInfoFqn is derived from the library identity
                    // (parsed once at apply from the property). When the
                    // property is unset, the FQN string is "" and the task
                    // is disabled below; the value never reaches code.
                    task.getBundleInfoFqn().set(
                            identity == null ? "" : identity.bundleInfoClass());
                    task.getOutputDirectory().set(
                            project.getLayout().getBuildDirectory().dir("generated/sources/java/bundle-info"));
                });

        // Eager configuration creation: when library_id is set, register
        // {libId}Bundle and {libId}BundleSources NOW so the consumer's
        // `dependencies { fooBundle(...) }` block in the build script
        // resolves against an existing configuration. Population (legacy
        // modules path or consumer-declared deps) feeds the same config
        // via standard Gradle dependency-declaration channels.
        if (identity != null) {
            registerBundleConfigurations(project, identity);
        }

        // Register the shadowJar configuration action HERE (in apply, not
        // afterEvaluate) so consumer customizations via
        // tasks.named<ShadowJar>("shadowJar") { ... } run AFTER ours and win
        // on conflict. Configuration actions execute in registration order
        // at task realization; an action registered inside afterEvaluate
        // would run last and silently overwrite consumer overrides.
        // The action body itself reads the library state lazily — by the
        // time the task realizes, afterEvaluate has fired and the DSL is
        // settled.
        registerShadowJarConfigurationAction(project, extension, identity);

        // Library DSL is populated from the consumer's allay { library { ... } }
        // block, which only runs after plugin-apply. Defer dep-population
        // and source-set wiring to afterEvaluate so we read the final
        // library state.
        project.afterEvaluate(p -> {
            LibraryExtension library = extension.getLibrary();
            String libraryId = properties.libraryId.getOrNull();

            if (identity == null || !library.isActive(libraryId) || extension.isConfiguredForLibrary()) {
                // No bundling needed — either library_id is unset, the
                // consumer didn't fill in version/modules, or this project
                // IS the library (it doesn't bundle itself).
                generateBundleInfo.configure(t -> t.setEnabled(false));
                return;
            }

            addBomPlatformDep(p, library, identity);
            registerPerLoaderSubstitution(p, library, identity, activeLoader.id());
            populateBundleConfigurations(p, library, identity);
            wireBundleInfoIntoSourceSet(p, generateBundleInfo);
            wireShadowJarOutputIntoAssemble(p);
        });
    }

    private static LibraryIdentity parseIdentity(String libraryId) {
        if (libraryId == null || libraryId.isBlank()) {
            return null;
        }
        return LibraryIdentity.parse(libraryId);
    }

    /**
     * Register the shadowJar configuration action and the dependent jar/
     * assemble rewiring. All of this runs at task realization time, so
     * library DSL state is read lazily inside the action body — by the
     * time the action runs, the consumer's library {} block has been
     * evaluated.
     */
    private void registerShadowJarConfigurationAction(
            Project project, AllayExtension extension, LibraryIdentity identity) {
        project.getTasks().named("shadowJar", ShadowJar.class, task -> {
            LibraryExtension library = extension.getLibrary();
            String libraryId = properties.libraryId.getOrNull();
            if (identity == null || !library.isActive(libraryId) || extension.isConfiguredForLibrary()) {
                // Bundling not active: shadowJar stays registered (so build scripts
                // that reference it don't fail) but produces nothing.
                task.setEnabled(false);
                return;
            }
            applyShadowJarConfiguration(project, task, library, identity);
        });

        // Disable the standard jar when bundling is active — its output would
        // be redundant with shadowJar and downstream artifact-selection would
        // be ambiguous. Read library state lazily for the same reason.
        project.getTasks().named("jar", Jar.class, task -> {
            AllayExtension ext = project.getExtensions().getByType(AllayExtension.class);
            LibraryExtension library = ext.getLibrary();
            String libraryId = properties.libraryId.getOrNull();
            if (identity != null && library.isActive(libraryId) && !ext.isConfiguredForLibrary()) {
                task.setEnabled(false);
            }
        });
    }

    private static void wireShadowJarOutputIntoAssemble(Project project) {
        project.getTasks().named("assemble").configure(task ->
                task.dependsOn(project.getTasks().named("shadowJar")));
    }

    /**
     * Eager step: create the {@code {libId}Bundle} and
     * {@code {libId}BundleSources} configurations from the
     * property-derived identity. Runs at plugin-apply time so the
     * consumer's {@code dependencies { fooBundle(...) }} block in the
     * build script body has a configuration to resolve against. The
     * configurations start empty; population happens later — either via
     * the legacy {@link #populateBundleConfigurations} flow (in
     * afterEvaluate when {@code library.isActive}) or via consumer
     * dep declarations.
     */
    private static void registerBundleConfigurations(Project project, LibraryIdentity identity) {
        ConfigurationContainer configurations = project.getConfigurations();

        String bundleName = identity.bundleConfigurationName();
        String sourcesName = bundleName + "Sources";

        // Single-config bucket form: accepts dependency declarations AND
        // can be resolved into files (the Shadow JAR pulls files off this
        // configuration). The role-based dependencyScope+resolvable pair
        // would be cleaner long-term but the consumer DSL ergonomics —
        // adding deps to a single named config — match this form.
        configurations.create(bundleName, c -> {
            c.setTransitive(false);
            c.setCanBeConsumed(false);
            c.setCanBeResolved(true);
            c.setDescription(
                    "Binary JARs of the bundled library (" + identity.group()
                            + ":" + identity.id() + ") that the Shadow JAR consumes.");
        });

        configurations.create(sourcesName, c -> {
            c.setTransitive(false);
            c.setCanBeConsumed(false);
            c.setCanBeResolved(true);
            c.setDescription(
                    "Source JARs of the bundled library (" + identity.group()
                            + ":" + identity.id() + ") for IDE attach. "
                            + "NEVER added to a source set.");
        });
    }

    /**
     * Loader-id segments that, when seen at the front of a library
     * module's name suffix, mean the dep is already loader-specific —
     * the {@link #registerPerLoaderSubstitution} rule must skip those
     * to stay idempotent. Mirrors the four loader IDs in
     * {@link LoaderProfile}; spelling them out here rather than reading
     * from the enum keeps this resolver self-contained and avoids a
     * circular dependency on the loader profile when this method is
     * unit-tested.
     */
    private static final Set<String> LOADER_SEGMENT_PREFIXES =
            Set.of("fabric-", "neoforge-", "forge-", "quilt-");

    /**
     * Compute the per-loader-substitution rewrite for a single requested
     * dep. Returns the post-rewrite module name, or {@code null} when
     * no rewrite applies. Pure function, unit-tested.
     *
     * <p>Rule: rewrite {@code {libGroup}:{libId}-{tail}} →
     * {@code {libGroup}:{libId}-{loaderId}-{tail}} when:
     * <ul>
     *   <li>the requested group equals {@code libGroup},</li>
     *   <li>the requested module starts with {@code {libId}-},</li>
     *   <li>the requested module is not {@code {libId}-bom} (the BOM
     *       is loader-agnostic), and</li>
     *   <li>the tail does not already start with a known loader segment
     *       (idempotent on already-prefixed coords).</li>
     * </ul>
     * Returns {@code null} otherwise.
     */
    static String computePerLoaderRewrite(
            String requestedGroup, String requestedModule,
            String libGroup, String libId, String loaderId) {
        if (!libGroup.equals(requestedGroup)) {
            return null;
        }
        String prefix = libId + "-";
        if (!requestedModule.startsWith(prefix)) {
            return null;
        }
        String tail = requestedModule.substring(prefix.length());
        if (tail.equals("bom")) {
            return null;
        }
        for (String knownLoader : LOADER_SEGMENT_PREFIXES) {
            if (tail.startsWith(knownLoader)) {
                return null;
            }
        }
        return libId + "-" + loaderId + "-" + tail;
    }

    /**
     * Register a dependency-substitution rule on {@code {libId}Bundle}
     * (SPEC §4.1) that rewrites consumer-declared module deps to the
     * active loader's variant when {@code library.perLoader = true}.
     * Lets consumers in a multi-loader build write loader-portable coords
     * like {@code troveBundle("me.roundaround:trove-config-gui")} and
     * have the right artifact resolved automatically.
     *
     * <p>The legacy {@code modules.set(...)} path
     * ({@link #populateBundleConfigurations}) still uses
     * {@code LibraryIdentity.moduleArtifactId} to pre-prefix coords when
     * {@code perLoader} is set; since that already produces a fully-
     * prefixed name, the substitution rule's idempotence guard skips it.
     * After A5 retires the legacy path, the substitution becomes the
     * single source of truth for loader-axis selection.
     */
    private static void registerPerLoaderSubstitution(
            Project project, LibraryExtension library, LibraryIdentity identity, String loaderId) {
        if (!library.getPerLoader().getOrElse(false)) {
            return;
        }
        String libGroup = identity.group();
        String libId = identity.id();
        String bundleName = identity.bundleConfigurationName();
        project.getConfigurations().named(bundleName, config ->
                config.getResolutionStrategy().getDependencySubstitution().all(sub -> {
                    ComponentSelector requested = sub.getRequested();
                    if (!(requested instanceof ModuleComponentSelector ms)) {
                        return;
                    }
                    String newModule = computePerLoaderRewrite(
                            ms.getGroup(), ms.getModule(), libGroup, libId, loaderId);
                    if (newModule == null) {
                        return;
                    }
                    String newCoord = ms.getVersion() == null || ms.getVersion().isEmpty()
                            ? libGroup + ":" + newModule
                            : libGroup + ":" + newModule + ":" + ms.getVersion();
                    sub.useTarget(newCoord,
                            "Allay perLoader: rewrite to active loader '" + loaderId + "'");
                }));
    }

    /**
     * Add {@code {libGroup}:{libId}-bom:{version}+{minecraftVersion}}
     * as a {@code platform(...)} dependency on {@code {libId}Bundle}
     * (SPEC §4.1, §5.4). The BOM's {@code <dependencyManagement>} pins
     * every {@code (loader, module)} pair at the release version, so
     * consumer-declared module deps on the configuration don't need to
     * spell out a version. Skipped when {@code library.version} is
     * unset / blank — without a version, there's no BOM coord to form.
     */
    private void addBomPlatformDep(
            Project project, LibraryExtension library, LibraryIdentity identity) {
        String version = library.getVersion().getOrNull();
        if (version == null || version.isBlank()) {
            return;
        }
        DependencyHandler dependencies = project.getDependencies();
        String bomCoord = identity.bomCoordinate(version, properties.minecraftVersion.get());
        dependencies.add(identity.bundleConfigurationName(), dependencies.platform(bomCoord));
    }

    /**
     * Legacy population step: when {@code library.modules} is non-empty,
     * resolve the per-module artifact IDs and add them to the already-
     * created {@code {libId}Bundle} / {@code Sources} configurations,
     * plus the consumer's {@code compileOnly} so source code can compile
     * against the un-relocated library types. Will be removed once
     * consumers have migrated to declaring deps in
     * {@code dependencies { fooBundle(...) }} directly.
     */
    private void populateBundleConfigurations(
            Project project, LibraryExtension library, LibraryIdentity identity) {
        DependencyHandler dependencies = project.getDependencies();
        String bundleName = identity.bundleConfigurationName();
        String sourcesName = bundleName + "Sources";

        String fullVersion = library.fullVersion(properties.minecraftVersion.get());
        List<String> artifactIds = library.resolvedArtifactIds(identity, activeLoader.id());

        for (String artifactId : artifactIds) {
            String coord = identity.group() + ":" + artifactId + ":" + fullVersion;
            dependencies.add(bundleName, coord);
            // Sources sibling — same coord with :sources classifier appended
            // via the single-string colon form.
            dependencies.add(sourcesName, coord + ":sources");
            // The bundle config feeds Shadow at JAR-assembly time, but the
            // consumer's source set also needs to compile against the
            // un-relocated library types — `import me.roundaround.trove.*`
            // resolves to the published library JAR's classes here, then
            // Shadow rewrites those references to the per-consumer namespace
            // in the bundled output. compileOnly (not implementation) so the
            // un-relocated copy never reaches runtimeClasspath: at runtime
            // the relocated classes inside shadowJar are the only copy on
            // the loader's classpath, satisfying the SPEC §6.5 coexistence
            // contract.
            dependencies.add(JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME, coord);
        }
    }

    private static void wireBundleInfoIntoSourceSet(
            Project project, TaskProvider<GenerateBundleInfoTask> generateBundleInfo) {
        JavaPluginExtension java = project.getExtensions().getByType(JavaPluginExtension.class);
        SourceSet main = java.getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME);
        main.getJava().srcDir(generateBundleInfo);
    }

    /**
     * Apply the Shadow plugin (only when bundling is active — the dep is
     * intentionally not on the consumer's plugin classpath until needed)
     * and configure {@code shadowJar} for the SPEC §5.9 contract:
     *
     * <ul>
     *   <li>Pull files off {@code {libId}Bundle} (binary JARs, never sources).</li>
     *   <li>Relocate {@code {libGroup}.{libId}} → {@code {groupId}.{modId}.{libId}}.
     *       Shadow rewrites bytecode references; the {@code doLast} hook below
     *       handles the JSON resource files Shadow doesn't touch.</li>
     *   <li>Resource path rewrite ({@code assets/{libId}/} →
     *       {@code assets/{modId}/}) at copy time via {@code eachFile}.</li>
     *   <li>Excludes: library lang files (already merged by
     *       {@code populateModResources}), library mixin configs (already
     *       extracted-and-renamed by {@code populateModResources}), the
     *       library's own mod manifest (the consumer's is canonical), and
     *       the unrelocated {@code BundleInfo.class} stub from the library
     *       (the per-consumer copy generated by {@code generateBundleInfo}
     *       carries the runtime values).</li>
     *   <li>{@code mergeServiceFiles()} so {@code META-INF/services} entries
     *       from the library survive shading.</li>
     *   <li>Empty archive classifier so {@code shadowJar}'s output IS the
     *       canonical primary artifact.</li>
     *   <li>Root {@code LICENSE} included as {@code LICENSE_{modId}}.</li>
     *   <li>{@code Allay-Plugin-Version} manifest attribute.</li>
     *   <li>{@code doLast} that opens the assembled JAR as a zip filesystem
     *       and rewrites the relocation prefix in any remaining
     *       {@code *.mixins.json} and the consumer's mod manifest.</li>
     * </ul>
     *
     * <p>Standard {@code jar} disabled, {@code assemble} routed through
     * {@code shadowJar}.
     */
    private void applyShadowJarConfiguration(
            Project project, ShadowJar task, LibraryExtension library, LibraryIdentity identity) {
        String groupId = properties.groupId.get();
        String modId = properties.modId.get();
        String modManifestPath = activeLoader.modManifestPath();
        String libNamespace = identity.assetNamespace();
        String originalPackage = identity.packagePrefix();
        String relocatedPackage = groupId + "." + modId + "." + identity.id();
        String allayVersion = AllayVersion.read();

        Configuration bundle = project.getConfigurations()
                .getByName(identity.bundleConfigurationName());

        // Source: bundle config (the binary library JARs) plus the consumer's
        // own compiled output (inherited via the Jar parent's main-source-set
        // CopySpec). Setting `getConfigurations()` is what triggers Shadow's
        // extract-and-merge dance — `from(bundle, ...)` would just copy the
        // JARs verbatim into the output without unpacking them. The
        // consumer's BundleInfo.class is generated under the library
        // namespace by generateBundleInfo, compiled into the main output,
        // then rewritten to the per-consumer FQN by `relocate`.
        task.getConfigurations().set(List.of(bundle));

        // Library-specific excludes that don't risk hitting the consumer's
        // own resources at the same path:
        //
        //   - Library lang files live under assets/{libNamespace}/lang/...;
        //     the consumer's lang lives under assets/{modId}/lang/..., so
        //     the path prefix already disambiguates. The eachFile rewrite
        //     below would otherwise rename library lang files INTO the
        //     consumer's namespace and clobber the merged file
        //     populateModResources produced — exclude before rewrite.
        //   - Library mixin configs ship under their library-author-chosen
        //     filename (RoundaLib's `core.mixins.json`, Trove's
        //     `trove-fabric-core.mixins.json`, …); the consumer's renamed
        //     copies are produced by populateModResources with a `{modId}.`
        //     filename prefix. The Spec below excludes any *.mixins.json
        //     whose last segment doesn't start with `{modId}.` — which
        //     keys on the only invariant that distinguishes the two
        //     across libraries with different mixin-naming conventions.
        String mixinPrefix = modId + ".";
        task.exclude("assets/" + libNamespace + "/lang/**");
        task.exclude(element -> {
            String name = element.getRelativePath().getLastName();
            return name.endsWith(".mixins.json") && !name.startsWith(mixinPrefix);
        });

        // Path-conflicting library originals — same JAR-internal path as
        // a consumer-side file:
        //
        //   - Loader manifests (fabric.mod.json / neoforge.mods.toml /
        //     mods.toml / quilt.mod.json) at the same root path.
        //   - {originalPackage}/gen/BundleInfo.class — both the library
        //     stub and the consumer's generated copy live at this path
        //     before relocation.
        //
        // For each pair, the consumer's copy reaches the merged tree via
        // the standard Jar CopySpec (registered at apply time, processed
        // FIRST in Shadow's merge order); the library's copy reaches it
        // later via the bundle config. DuplicatesStrategy.EXCLUDE means
        // first-seen wins, so the consumer's copy survives and the
        // library's copy is dropped without an explicit exclude pattern.
        // This avoids the "exclude pattern accidentally matches the
        // consumer's file at the same path" trap that explicit task-level
        // excludes fall into.
        task.setDuplicatesStrategy(org.gradle.api.file.DuplicatesStrategy.EXCLUDE);

        task.relocate(originalPackage, relocatedPackage);
        task.getArchiveClassifier().set("");
        task.mergeServiceFiles();

        // Resource path rewrite: assets/{libId}/<rest> → assets/{modId}/<rest>.
        // Shadow inherits the standard CopySpec API; eachFile lets us mutate the
        // path at copy time before the file is written into the JAR. Use
        // RelativePath.parse so the new path REPLACES the source path rather
        // than being appended to it (the .append(true, …) overload concatenates
        // — verified the hard way during Phase 11e bring-up).
        String libAssetPrefix = "assets/" + libNamespace + "/";
        String modAssetPrefix = "assets/" + modId + "/";
        task.eachFile(spec -> {
            String path = spec.getRelativePath().getPathString();
            if (path.startsWith(libAssetPrefix)) {
                String relocatedPath = modAssetPrefix + path.substring(libAssetPrefix.length());
                spec.setRelativePath(org.gradle.api.file.RelativePath.parse(true, relocatedPath));
            }
        });

        // LICENSE_{modId} — root LICENSE included with a per-consumer name so
        // bundling consumers aren't accidentally distributing under just the
        // library's name.
        task.from(new File(project.getRootDir(), "LICENSE"),
                copySpec -> copySpec.rename(name -> "LICENSE_" + modId));

        task.getManifest().getAttributes().put("Allay-Plugin-Version", allayVersion);

        // doLast: Shadow only relocates BYTECODE; JSON/text resources need a
        // separate text-substitution pass. Open the assembled JAR as a zip
        // filesystem, walk every remaining .mixins.json (the consumer's own
        // configs already reference relocated packages via Phase 11d's
        // rewriter, but a stray one shipped from src/main/resources may still
        // contain the unrelocated string) AND the consumer's mod manifest, and
        // do a verbatim string replacement.
        task.doLast("relocateJsonResources", action ->
                relocateJsonResources(task.getArchiveFile().get().getAsFile(),
                        modManifestPath, originalPackage, relocatedPackage));
    }

    /**
     * Open the assembled JAR as a zip filesystem and rewrite the original
     * library package prefix to the relocated one in (a) every remaining
     * {@code *.mixins.json} at the JAR root, and (b) the consumer's mod
     * manifest at {@code modManifestPath}. Mirrors the predecessor's
     * {@code relocateJsonResources} doLast — Shadow only rewrites
     * bytecode, so this catches the JSON/TOML resources.
     *
     * <p>Package-private so the unit test can drive it against a fixture
     * JAR without spinning up Gradle's TestKit.
     */
    static void relocateJsonResources(
            File jarFile, String modManifestPath, String originalPackage, String relocatedPackage) {
        URI jarUri = URI.create("jar:" + jarFile.toURI());
        try (FileSystem fs = FileSystems.newFileSystem(jarUri, Map.of())) {
            try (Stream<Path> entries = Files.list(fs.getPath("/"))) {
                entries.filter(p -> p.getFileName().toString().endsWith(".mixins.json"))
                        .forEach(p -> rewriteFileContent(p, originalPackage, relocatedPackage));
            }
            Path manifest = fs.getPath("/" + modManifestPath);
            if (Files.exists(manifest)) {
                rewriteFileContent(manifest, originalPackage, relocatedPackage);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to relocate JSON/TOML resources in shadow JAR", e);
        }
    }

    private static void rewriteFileContent(Path path, String original, String relocated) {
        try {
            String content = Files.readString(path, StandardCharsets.UTF_8);
            String rewritten = content.replace(original, relocated);
            if (!rewritten.equals(content)) {
                Files.writeString(path, rewritten, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to rewrite content in " + path, e);
        }
    }
}
