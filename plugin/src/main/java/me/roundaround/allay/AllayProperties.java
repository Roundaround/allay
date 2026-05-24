package me.roundaround.allay;

import me.roundaround.allay.properties.SubprojectPropertyValueSource;
import me.roundaround.allay.versions.VersionDefaults;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Provider-based reader for Allay's gradle.properties surface (SPEC §3).
 *
 * <p>All accessors return {@link Provider} so reads are configuration-cache
 * tracked: a property change invalidates the cache the same way it would
 * invalidate any other build input. Defaults declared in §3.2 are applied
 * here so consumers see them as a single source of truth.
 *
 * <p>Required properties (§3.1) have no default. {@link #validateRequired()}
 * eagerly checks presence and throws a {@link GradleException} listing every
 * missing property at once, so a misconfigured project gets one actionable
 * failure instead of N successive ones.
 *
 * <h2>Resolution order</h2>
 *
 * Each property is resolved in this order, first non-null wins:
 *
 * <ol>
 *   <li><strong>Subproject {@code gradle.properties}</strong> —
 *       {@code {projectDir}/gradle.properties} if it exists. Read via
 *       {@link SubprojectPropertyValueSource} so the file is registered
 *       as a configuration-cache input and edits invalidate the CC entry.
 *       Subproject (more specific) wins over root (broader), matching
 *       Gradle's own {@code findProperty} resolution intuition.</li>
 *   <li><strong>Gradle properties</strong> — root {@code gradle.properties},
 *       {@code ~/.gradle/gradle.properties}, {@code -P} CLI flags,
 *       {@code org.gradle.project.<name>}/{@code ORG_GRADLE_PROJECT_<name>}.</li>
 * </ol>
 *
 * <p>This split lets multi-subproject library layouts (e.g. one Allay
 * subproject per (module × loader) pair) carry per-subproject identity
 * — every subproject keeps its own {@code mod_id} / {@code loader_version}
 * — while shared values (typically {@code group_id} /
 * {@code mod_version} / {@code minecraft_version}) live once in the root
 * file. A subproject without its own {@code gradle.properties} still
 * sees every root-set value through the Gradle-properties fallback.
 */
public final class AllayProperties {

    public final Provider<String> groupId;
    public final Provider<String> modId;
    public final Provider<String> modVersion;
    public final Provider<String> minecraftVersion;
    public final Provider<String> loaderVersion;
    /**
     * MC version SEGMENT used in the loader's launcher maven coord.
     * Defaults to {@link #minecraftVersion}; overridable when the loader's
     * published versioning convention pegs its coord to a different MC
     * version than the consumer wants on the runtime classpath.
     *
     * <p>Canonical use: <strong>Forge</strong>. Forge publishes
     * {@code net.minecraftforge:forge:{mc.major.minor}-{forge}} (e.g.,
     * {@code 26.1-62.0.9}) where the MC segment is the MC <em>major.minor</em>
     * (e.g., {@code 26.1}) even though the userdev was actually built
     * against a specific patch (e.g., {@code 26.1.2}). Consumers who want
     * MC 26.1.2 bytecode for binpatch checksum-matching (SPEC §5.20.3)
     * must set {@code minecraft_version=26.1.2} for the Mojang JAR fetch
     * + {@code loader_mc_segment=26.1} for the Forge coord resolution.
     *
     * <p>NeoForge: irrelevant. NeoForge's coord ({@code
     * net.neoforged:neoforge:{full-loader-version}}) doesn't include an
     * MC segment; this property has no effect. The default
     * ({@code minecraft_version}) is fine and consistent with the
     * single-MC-version case.
     *
     * <p>Fabric / Quilt: irrelevant for the same reason — their loader
     * coords are MC-version-independent.
     *
     * <p>AL-046 Phase 3.5.
     */
    public final Provider<String> loaderMcSegment;

    public final Provider<String> loader;
    public final Provider<Boolean> allayDisabled;
    /**
     * Trove TR-003 loader-neutral library mode: when {@code true}, this
     * subproject publishes a single loader-neutral JAR rather than a
     * per-loader axis JAR. Allay skips loader-artifact resolution +
     * per-loader manifest emission + run-config generation + interface-
     * injection / mixin-config / game-JAR patching pipelines for this
     * subproject; only the loader-agnostic configurators run
     * ({@link me.roundaround.allay.config.CorePluginsConfigurator},
     * {@link me.roundaround.allay.config.GameArtifactConfigurator},
     * {@link me.roundaround.allay.config.AnnotationsConfigurator},
     * {@link me.roundaround.allay.config.PublishingConfigurator},
     * {@link me.roundaround.allay.config.StandardTasksConfigurator}).
     * {@link #loaderVersion} is not required when this is {@code true}
     * (see {@link #validateRequired()}).
     */
    public final Provider<Boolean> loaderNeutral;
    public final Provider<Integer> javaVersion;
    public final Provider<String> fabricVersion;
    public final Provider<String> modMenuVersion;
    public final Provider<Boolean> modMenuCompileOnly;
    public final Provider<Boolean> initLoaderTesting;
    /**
     * NeoForge-only opt-out for the {@code :stripNeoForgeCoremods} task.
     * Defaults to {@code true} because the alternative is a hard crash
     * during {@code Bootstrap.bootStrap} (Mojang 26.1's
     * {@code Structure.settings} is {@code protected}, NeoForge's
     * {@code ReplaceFieldWithGetterAccess} coremod requires
     * {@code private}). Set {@code allay_neoforge_strip_coremods=false}
     * to skip the task and run against the unmodified NeoForge JAR —
     * useful for debugging coremod interactions.
     */
    public final Provider<Boolean> neoforgeStripCoremods;
    /**
     * Forge-only opt-out for the {@code :stripForgeTransformers} task.
     * Defaults to {@code true} because the alternative is a hard crash
     * during Minecraft's {@code Bootstrap.bootStrap}: Forge's
     * {@code FieldToMethodTransformer} requires fields like
     * {@code FireBlock.fluid} to be {@code private} (Forge ships
     * source patches that narrow Mojang's vanilla access down to
     * {@code private} so the transformer can safely redirect reads to
     * Forge's hook methods), but Allay doesn't run Forge's source-patch
     * pipeline, so the field stays at its 26.1 vanilla access and the
     * transformer's precondition fails. Set
     * {@code allay_forge_strip_transformers=false} in
     * {@code gradle.properties} to skip the task and run against the
     * unmodified Forge JAR — useful for debugging transformer
     * interactions. Same structural shape as
     * {@link #neoforgeStripCoremods}.
     */
    public final Provider<Boolean> forgeStripTransformers;
    /**
     * Forge-only opt-out for the
     * {@code :disableForgeEarlyWindow} task. Defaults to {@code true}
     * on Linux because Forge's {@code fmlearlydisplay} splash fails
     * on Wayland sessions in two distinct ways — a
     * {@code glfwInit failed} GUI dialog and a
     * position-query crash report (AL-045) — both originating in
     * the same fmlearlydisplay GLFW init path. Disabling the splash
     * via FML's own {@code earlyWindowControl} config flag lets MC's
     * later {@code GLX._initGlfw} (which explicitly hints
     * {@code GLFW_PLATFORM_X11}) be the first GLFW init, sidestepping
     * the Wayland selection entirely. The task no-ops on
     * Windows/macOS (which don't hit the Wayland interaction) and on
     * Forge-server runs. Set
     * {@code allay_forge_disable_early_window=false} on a
     * Wayland-clean machine that wants the dev splash back —
     * runClient will then run with fmlearlydisplay enabled.
     */
    public final Provider<Boolean> forgeDisableEarlyWindow;
    /**
     * AL-047 Phase A opt-in: route the active loader subproject through
     * the production-install runtime model
     * ({@code installProductionLoaderClient} → AL-047 Phase B/C wiring)
     * instead of AL-046's binpatch+AT runtime pipeline (§5.20.3).
     * Defaults to {@code false} while AL-047 is in flight so existing
     * consumers keep getting the AL-046 runtime; flip per-subproject
     * with {@code allay_use_production_install=true} in
     * {@code gradle.properties} to validate the new path. Once AL-047
     * Phase D ships and end-to-end works on all three loaders, the
     * default flips and the flag retires.
     *
     * <p>No-op on Fabric / Quilt subprojects — those loaders have no
     * installer step, and their runtime path is unaffected by this
     * flag in Phase A. AL-047 Phase C will handle their launch via
     * the existing knot/loader entry point.
     */
    public final Provider<Boolean> useProductionInstall;
    public final Provider<String> qslVersion;
    public final Provider<String> jetbrainsAnnotations;
    public final Provider<Boolean> allayPluginMavenLocal;
    public final Provider<Boolean> allayPluginSnapshot;
    public final Provider<String> selfHostedMavenName;
    public final Provider<String> selfHostedMavenUrl;
    public final Provider<String> selfHostedMavenUser;
    public final Provider<String> selfHostedMavenPass;
    public final Provider<String> modrinthToken;
    public final Provider<String> curseforgeToken;

    private final ProviderFactory providers;
    private final java.io.File subprojectPropertiesFile;
    private final java.nio.file.Path allayCacheRoot;

    private AllayProperties(Project project) {
        this.providers = project.getProviders();
        this.subprojectPropertiesFile =
                project.getLayout().getProjectDirectory().file("gradle.properties").getAsFile();
        // AL-010 half 2: the per-user Allay cache root
        // ({gradleUserHome}/caches/allay) is where the
        // :allayResolveVersions task writes per-MC version-defaults
        // overrides. Resolved-Provider accessors thread this into
        // VersionDefaults' resolvers so the cache merges over the
        // static table on a per-field basis. Captured once at
        // construction so resolver call sites don't reach back into
        // Project for it (cleaner Provider chain, no eager Project
        // lookup at task-execution time).
        this.allayCacheRoot = project.getGradle().getGradleUserHomeDir().toPath().resolve("caches/allay");

        this.groupId = property("group_id");
        this.modId = property("mod_id");
        this.modVersion = property("mod_version");
        this.minecraftVersion = property("minecraft_version");
        this.loaderVersion = property("loader_version");
        // Defaults to minecraft_version; consumers override when the
        // loader's coord pegs to a different MC segment (Forge's
        // major.minor vs Mojang's patch).
        this.loaderMcSegment = property("loader_mc_segment").orElse(this.minecraftVersion);

        this.loader = property("loader").orElse("fabric");
        this.allayDisabled = property("allay_disabled").map(Boolean::parseBoolean).orElse(false);
        this.loaderNeutral = property("loader_neutral").map(Boolean::parseBoolean).orElse(false);
        this.javaVersion = property("java_version").map(Integer::parseInt).orElse(25);
        this.fabricVersion = property("fabric_version");
        this.modMenuVersion = property("mod_menu_version");
        this.modMenuCompileOnly = property("mod_menu_compile_only").map(Boolean::parseBoolean).orElse(false);
        this.initLoaderTesting = property("init_loader_testing").map(Boolean::parseBoolean).orElse(false);
        // AL-046 Phase 4: flip these three defaults from true → false.
        // The runtime binary-patch + bytecode-AT pipeline (SPEC §5.20.3)
        // makes the underlying crashes these workarounds masked no
        // longer happen — binpatched MC has the field access the
        // coremods/transformers expect, and runs the correct GLFW init
        // order. Flags stay so a maintainer hitting a §5.20-pipeline
        // regression can flip back manually for diagnostic comparison.
        this.neoforgeStripCoremods = property("allay_neoforge_strip_coremods").map(Boolean::parseBoolean).orElse(false);
        this.forgeStripTransformers = property("allay_forge_strip_transformers").map(Boolean::parseBoolean).orElse(false);
        this.forgeDisableEarlyWindow = property("allay_forge_disable_early_window").map(Boolean::parseBoolean).orElse(false);
        // AL-047 Phase A opt-in: gates LoaderInstallConfigurator's
        // task registration. Defaults to false until the AL-047
        // migration finishes; flip per-subproject in gradle.properties
        // to validate the new path.
        this.useProductionInstall = property("allay_use_production_install").map(Boolean::parseBoolean).orElse(false);
        this.qslVersion = property("qsl_version");
        this.jetbrainsAnnotations = property("jetbrains_annotations");
        this.allayPluginMavenLocal = property("allay_plugin_maven_local").map(Boolean::parseBoolean).orElse(true);
        this.allayPluginSnapshot = property("allay_plugin_snapshot").map(Boolean::parseBoolean).orElse(false);
        this.selfHostedMavenName = property("selfHostedMavenName").orElse("SelfHostedMaven");
        this.selfHostedMavenUrl = property("selfHostedMavenUrl");
        this.selfHostedMavenUser = property("selfHostedMavenUser");
        this.selfHostedMavenPass = property("selfHostedMavenPass");
        this.modrinthToken = property("modrinth_token");
        this.curseforgeToken = property("curseforge_token");
    }

    /**
     * Resolution helper applied to every property. Tries the subproject's
     * {@code gradle.properties} first via {@link SubprojectPropertyValueSource}
     * (more specific = wins), falls back to standard Gradle properties
     * ({@code providers.gradleProperty}) for shared values inherited from the
     * root or {@code ~/.gradle/gradle.properties}.
     *
     * <p>Both sources participate in the configuration cache: the subproject
     * side via the {@link SubprojectPropertyValueSource.Params#getPropertiesFile()}
     * fingerprint, the Gradle-properties side via Gradle's standard
     * property-change invalidation.
     */
    private Provider<String> property(String name) {
        Provider<String> fromSubproject = providers.of(
                SubprojectPropertyValueSource.class,
                spec -> spec.parameters(p -> {
                    if (subprojectPropertiesFile.isFile()) {
                        p.getPropertiesFile().set(subprojectPropertiesFile);
                    }
                    p.getPropertyName().set(name);
                }));
        Provider<String> fromGradle = providers.gradleProperty(name);
        return fromSubproject.orElse(fromGradle);
    }

    public static AllayProperties read(Project project) {
        return new AllayProperties(project);
    }

    /**
     * Throws {@link GradleException} if any required property (§3.1) is
     * missing. Lists every missing property in one message so the user
     * doesn't fix them one at a time.
     *
     * <p>When {@link #loaderNeutral} is {@code true} (TR-003 loader-neutral
     * library mode), {@code loader_version} is omitted from the required set
     * — a loader-neutral subproject has no loader axis to pin.
     */
    public void validateRequired() {
        List<String> missing = new ArrayList<>();
        if (!groupId.isPresent()) missing.add("group_id");
        if (!modId.isPresent()) missing.add("mod_id");
        if (!modVersion.isPresent()) missing.add("mod_version");
        if (!minecraftVersion.isPresent()) missing.add("minecraft_version");
        if (!loaderNeutral.get() && !loaderVersion.isPresent()) missing.add("loader_version");

        if (!missing.isEmpty()) {
            throw new GradleException(
                    "Allay requires the following gradle.properties values to be set: "
                            + String.join(", ", missing) + "."
                            + " See SPEC.md §3.1 for the required property surface.");
        }
    }

    /**
     * Returns {@code true} when both Maven publishing credentials are set —
     * the precondition for applying maven-publish (§5.2, §5.8).
     */
    public boolean hasMavenCredentials() {
        return selfHostedMavenUser.isPresent() && selfHostedMavenPass.isPresent();
    }

    /**
     * Returns {@code true} when a self-hosted Maven URL has been configured.
     * Gates registration of the self-hosted repository on both the resolution
     * side ({@code CompilationConfigurator}) and the publishing side
     * ({@code PublishingConfigurator}). The plugin no longer ships with a
     * single-tenant default URL (§5.2 / §5.8 / §3.2 {@code selfHostedMavenUrl}).
     */
    public boolean hasSelfHostedMaven() {
        return selfHostedMavenUrl.isPresent();
    }

    /**
     * The full project version: {@code {modVersion}+{minecraftVersion}}.
     * Lazy — resolves only when the resulting provider is queried.
     */
    public Provider<String> fullVersion() {
        return modVersion.zip(minecraftVersion, (mv, mc) -> mv + "+" + mc);
    }

    /**
     * AL-010: resolved variant of {@link #loaderVersion} — when the raw
     * value is the {@link VersionDefaults#SENTINEL "latest"} sentinel,
     * the curated table is consulted using the current
     * {@link #minecraftVersion} + {@link #loader}; any other value is
     * passed through verbatim.
     *
     * <p>Callers that need the actual loader version string (launcher
     * coords, test framework coords, manifest patcher inputs) consume
     * this Provider; callers that only need to check whether the
     * property is set ({@code .isPresent()}, e.g.
     * {@link #validateRequired()} or umbrella-mode detection) stay on
     * the raw {@link #loaderVersion} field so a {@code =latest} value
     * doesn't force the resolver before the user has fixed every other
     * missing required property.
     *
     * <p>Per Gradle's {@link Provider#map} semantics, the transformer
     * fires on {@code .isPresent()} as well as {@code .get()} — so this
     * Provider must only be queried where a thrown
     * {@link GradleException} from a bad sentinel resolution is the
     * desired surface (i.e. real consumer sites, where the user is
     * trying to USE the value and an actionable error is appropriate).
     */
    public Provider<String> resolvedLoaderVersion() {
        return loaderVersion.map(raw -> {
            if (!VersionDefaults.isSentinel(raw)) {
                return raw;
            }
            return VersionDefaults.resolveLoaderVersion(
                    minecraftVersion.getOrNull(), loader.getOrNull(), allayCacheRoot);
        });
    }

    /**
     * Resolved variant of {@link #fabricVersion}. Same sentinel
     * semantics as {@link #resolvedLoaderVersion()}; see that method's
     * javadoc for the .isPresent()-fires-the-resolver caveat.
     */
    public Provider<String> resolvedFabricVersion() {
        return fabricVersion.map(raw -> {
            if (!VersionDefaults.isSentinel(raw)) {
                return raw;
            }
            return VersionDefaults.resolveFabricApi(minecraftVersion.getOrNull(), allayCacheRoot);
        });
    }

    /**
     * Resolved variant of {@link #modMenuVersion}. Same sentinel
     * semantics as {@link #resolvedLoaderVersion()}; see that method's
     * javadoc for the .isPresent()-fires-the-resolver caveat.
     */
    public Provider<String> resolvedModMenuVersion() {
        return modMenuVersion.map(raw -> {
            if (!VersionDefaults.isSentinel(raw)) {
                return raw;
            }
            return VersionDefaults.resolveModMenu(minecraftVersion.getOrNull(), allayCacheRoot);
        });
    }

    /**
     * AL-010 half 2: the per-user Allay cache root
     * ({@code {gradleUserHome}/caches/allay}). Exposed so the
     * {@code :allayResolveVersions} task knows where to write the
     * version-cache JSON; resolver accessors already consume this
     * internally.
     */
    public java.nio.file.Path allayCacheRoot() {
        return allayCacheRoot;
    }
}
