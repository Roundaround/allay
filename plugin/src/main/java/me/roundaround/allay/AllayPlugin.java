package me.roundaround.allay;

import me.roundaround.allay.versions.VersionDefaults;
import me.roundaround.allay.versions.VersionDefaultsCache;
import me.roundaround.allay.config.AnnotationsConfigurator;
import me.roundaround.allay.config.BootstrapConfigurator;
import me.roundaround.allay.config.CleanupConfigurator;
import me.roundaround.allay.config.CommonSourcesConfigurator;
import me.roundaround.allay.config.CompilationConfigurator;
import me.roundaround.allay.config.Configurator;
import me.roundaround.allay.config.GameSourceAttachConfigurator;
import me.roundaround.allay.config.ConstantsConfigurator;
import me.roundaround.allay.config.CorePluginsConfigurator;
import me.roundaround.allay.config.DatagenConfigurator;
import me.roundaround.allay.config.DevWorldConfigurator;
import me.roundaround.allay.config.GameTestConfigurator;
import me.roundaround.allay.config.ExtensionsConfigurator;
import me.roundaround.allay.config.GameArtifactConfigurator;
import me.roundaround.allay.config.InterfaceInjectionsConfigurator;
import me.roundaround.allay.config.LibraryBundleConfigurator;
import me.roundaround.allay.config.LoaderInstallConfigurator;
import me.roundaround.allay.config.LoaderPatchConfigurator;
import me.roundaround.allay.config.ModHostingPublishingConfigurator;
import me.roundaround.allay.config.PatchGameJarConfigurator;
import me.roundaround.allay.config.PublishingConfigurator;
import me.roundaround.allay.config.ResourcesConfigurator;
import me.roundaround.allay.config.RunConfigConfigurator;
import me.roundaround.allay.config.SourcesConfigurator;
import me.roundaround.allay.config.StandardTasksConfigurator;
import me.roundaround.allay.config.VerifyDerivedVersionsConfigurator;
import me.roundaround.allay.config.VersionsConfigurator;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Plugin;
import org.gradle.api.Project;

import java.util.ArrayList;
import java.util.List;

public class AllayPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        project.getLogger().lifecycle("Allay v{}", AllayVersion.read());

        // Configurators that ALWAYS run, regardless of disabled / umbrella mode,
        // because they own scaffolding the umbrella project itself needs:
        //   - BootstrapConfigurator: registers `bootstrapLoaderSubprojects`
        //     so the umbrella can scaffold fabric/, neoforge/, forge/.
        //   - ExtensionsConfigurator: registers the `allay { … }` DSL
        //     extension AND, for subprojects whose parent is also an Allay
        //     project, wires every managed Property to inherit from the
        //     parent's extension (DSL hoist). The umbrella declares
        //     shared DSL config in its root build.gradle.kts; each loader
        //     subproject's extension picks up those values automatically.
        new BootstrapConfigurator().apply(project);
        new ExtensionsConfigurator().apply(project);

        AllayProperties properties = AllayProperties.read(project);

        // Register :allayResolveVersions before the disabled / umbrella
        // early-returns so the task is reachable even when the rest of
        // the configurator chain skips. A maintainer needs to be able to
        // populate the version cache without flipping allay_disabled off.
        new VersionsConfigurator(properties).apply(project);

        if (properties.allayDisabled.get()) {
            // Disabled subproject: apply java-library only so the IDE still treats this
            // as a valid Java project (source sets exist, the editor recognizes Java
            // files), then return without validating required properties or running any
            // further configurator. Use case: a NeoForge subproject that's been
            // temporarily shelved while NeoForge catches up to the parent project's
            // minecraft_version.
            project.getPluginManager().apply("java-library");
            project.getLogger().lifecycle(
                    "Allay disabled for this project (allay_disabled=true). "
                            + "Plugin applies java-library + registers `allay {}` (so an "
                            + "umbrella can still declare shared DSL config for children); "
                            + "no further Allay configurators run.");
            return;
        }

        if (isUmbrellaProject(project, properties)) {
            // Umbrella mode: a project with no `loader_version`
            // AND at least one subproject can't compile or publish itself, but
            // it CAN host a shared `allay { … }` block whose values flow into
            // each loader subproject's extension via the convention-wiring in
            // ExtensionsConfigurator. The bootstrap task is already registered
            // above; everything else (compilation, game artifacts, runs,
            // resources, publishing, …) only makes sense for a project that
            // actually targets a loader, so we skip the remaining configurators
            // here. validateRequired() is skipped intentionally — the umbrella's
            // loader_version is genuinely absent by design, and child subprojects
            // run their own validation when their plugin applies.
            //
            // The umbrella DOES register a `generateConstants`
            // task so loader subprojects can srcDir-pull its output into their
            // own source sets, putting shared (loader-agnostic) constants into a
            // single generated file rather than three identical per-loader
            // copies. The umbrella's task omits LOADER / LOADER_VERSION and
            // emits to a distinct `constants-common` output dir; see
            // ConstantsConfigurator's umbrella-mode branch.
            project.getLogger().lifecycle(
                    "Allay umbrella mode for this project (no `loader_version`, has "
                            + "subprojects). Registered `allay {}` for loader subprojects "
                            + "to inherit + `generateConstants` for shared constants; "
                            + "skipping compile / run / publish configurators.");
            ConstantsConfigurator.forUmbrella(properties).apply(project);
            return;
        }

        properties.validateRequired();

        if (sentinelCacheMissing(properties)) {
            // AL-075: several configurators resolve `=latest` sentinels at apply
            // time, so continuing would throw during configuration — which also
            // configured-away the very `allayResolveVersions` invocation the
            // error message recommends (chicken-and-egg on every cold machine).
            // Degrade to a resolve-only project instead: apply() completes, the
            // resolve task is runnable, and any OTHER requested task fails at
            // task-graph time with the actionable message.
            enterVersionResolveOnlyMode(project, properties);
            return;
        }

        if (properties.loaderNeutral.get()) {
            // Loader-neutral library mode: this subproject
            // publishes a single loader-neutral JAR (no `trove-{loader}-`
            // segment in the coord) rather than one JAR per Fabric / NeoForge
            // / Forge axis. Used for modules whose bytecode is identical
            // across loaders AND whose deps don't pin a loader axis
            // (`common`, `observables`, `network`, `config`).
            //
            // Skip the per-loader-only configurators — manifest emission,
            // mixin pipeline, interface-injection writer, runConfig
            // registration, mod-hosting publish, library bundling (consumer
            // concept, not a library one), constants gen, dev world, cleanup.
            // Keep the loader-agnostic subset: java-library + maven-publish
            // (CorePluginsConfigurator), the loader-agnostic half of
            // CompilationConfigurator (JetBrains annotations + plugin API on
            // compileOnly, Java release config, Mojang libraries + Maven
            // Central + optional Maven Local repos — passing
            // null for activeLoader makes the loader-axis-specific bits in
            // CompilationConfigurator skip themselves via the
            // activeLoader != null guards), Mojang library
            // JAR resolution (GameArtifactConfigurator — explicitly loader-
            // agnostic per its plugin-apply comment), patched game JAR
            // (PatchGameJarConfigurator — loader-agnostic; for loader-neutral
            // libraries with no @InjectedInterface sources the patch step is
            // a no-op byte-copy), IDE source attachment + compileOnly wiring
            // of the patched JAR (GameSourceAttachConfigurator), annotation
            // processing (AnnotationsConfigurator), Maven publication wiring
            // (PublishingConfigurator), jar manifest / test fixups
            // (StandardTasksConfigurator).
            //
            // libraryMode() / loaderNeutralLibraryMode() are
            // both still legal here — they set DSL flags consumed by other
            // configurators, none of which run in this mode anyway, so the
            // DSL methods are effectively documentation in loader-neutral
            // mode. validateRequired() above relaxed loader_version for this
            // mode (see AllayProperties).
            project.getLogger().lifecycle(
                    "Allay loader-neutral library mode for this project "
                            + "(loader_neutral=true). Publishes a single loader-neutral JAR; "
                            + "skipping every per-loader configurator (manifest emission, "
                            + "mixin pipeline, runConfig, mod-hosting).");
            List<Configurator> neutralConfigurators = List.of(
                    new CorePluginsConfigurator(properties),
                    new CompilationConfigurator(properties, null),
                    new GameArtifactConfigurator(properties),
                    new AnnotationsConfigurator(properties),
                    new PatchGameJarConfigurator(properties),
                    new GameSourceAttachConfigurator(properties),
                    new PublishingConfigurator(properties),
                    new StandardTasksConfigurator(properties));
            for (Configurator configurator : neutralConfigurators) {
                configurator.apply(project);
            }
            return;
        }

        // Resolve the active loader once at apply time so every per-loader configurator
        // dispatches off the same instance and the failure on an unknown loader id
        // surfaces here (clear, single message) rather than later in some downstream
        // task's error path.
        LoaderProfile activeLoader = LoaderProfile.byId(properties.loader.get());

        List<Configurator> configurators = List.of(
                new CorePluginsConfigurator(properties),
                new CompilationConfigurator(properties, activeLoader),
                new CommonSourcesConfigurator(),
                new GameArtifactConfigurator(properties, activeLoader),
                new RunConfigConfigurator(properties, activeLoader),
                // Loader-neutral data generation: registers the `runData`
                // JavaExec task that launches trove-datagen's DatagenLauncher
                // against the RAW client jar + Mojang libs + consumer classes
                // + unrelocated libBundle jars (no loader, no launch profile)
                // for every @DataGen-marked provider. Registered after
                // RunConfigConfigurator; needs `processAnnotations` to exist,
                // which AnnotationsConfigurator registers later in this list,
                // but the named() lookup is deferred into the registration
                // closure, so the apply-order is fine.
                new DatagenConfigurator(properties, activeLoader),
                // Game-test tasks: re-groups the runClientGameTests / runServerGameTests
                // tasks RunConfigConfigurator registered and wires their
                // -Dtrove.gametest.* system properties from the @ClientGameTest
                // / @ServerGameTest scan. Registered right after
                // DatagenConfigurator (same afterEvaluate-on-processAnnotations
                // shape); skipped in umbrella / disabled / loader-neutral modes
                // along with the rest of this list.
                new GameTestConfigurator(properties, activeLoader),
                new ConstantsConfigurator(properties, activeLoader),
                new AnnotationsConfigurator(properties),
                // LibraryBundleConfigurator must run BEFORE ResourcesConfigurator: both
                // use afterEvaluate, and Gradle invokes afterEvaluate actions in
                // registration order. ResourcesConfigurator's afterEvaluate looks up the
                // {libId}Bundle configuration to feed into populateModResources for
                // library lang merging — it has to exist by then.
                new LibraryBundleConfigurator(properties, activeLoader),
                // ResourcesConfigurator must run AFTER AnnotationsConfigurator so its
                // populateModResources can reference the processAnnotations task by name
                // when wiring its scanResultFile input.
                new ResourcesConfigurator(properties, activeLoader),
                // Regression gate for the version-agnostic model: compares
                // the values this build derived from minecraft_version
                // against what that Minecraft release's own metadata says.
                // Must run AFTER ResourcesConfigurator — populateModResources
                // is both its input and the task that produces the output it
                // checks.
                new VerifyDerivedVersionsConfigurator(properties, activeLoader),
                new DevWorldConfigurator(),
                new InterfaceInjectionsConfigurator(activeLoader),
                // Source-generation: hoists `genGameSources`
                // onto the root project (shared with the other game-artifact
                // fetchers, same per-Gradle-user-home cache); registers
                // `genPatchedGameSources` per-applying-project (its plan is
                // derived from this project's source tree + .classtweaker).
                // Runs after AnnotationsConfigurator / ResourcesConfigurator
                // for consistency with the rest of the pipeline order, but
                // the only hard ordering it needs is "after
                // GameArtifactConfigurator" (its fetchGameJars +
                // resolveGameLibraries inputs).
                new SourcesConfigurator(properties, activeLoader),
                // Compile-time JAR patching: registers
                // `patchGameJarForInjection` and wires its output onto
                // compileOnly so consumer code compiles against the
                // modified contracts (widened access, injected interfaces,
                // stripped final). Pairs with GameArtifactConfigurator's
                // split client-JAR wiring (raw JAR stays on runtimeOnly).
                // Must run AFTER GameArtifactConfigurator (the raw client
                // JAR has to be off `minecraft` before this configurator
                // adds the patched JAR to compileOnly, otherwise both
                // raw and patched land on the compile classpath together).
                new PatchGameJarConfigurator(properties, activeLoader),
                // IDE source attachment: rewrites patched bytecode +
                // sources output paths into a local Maven repo layout so
                // IntelliJ auto-discovers the -sources.jar during sync.
                // Must run AFTER SourcesConfigurator (genPatchedGameSources)
                // and PatchGameJarConfigurator (patchGameJarForInjection).
                new GameSourceAttachConfigurator(properties, activeLoader),
                // Source-pipeline tasks for IDE source attach: extract +
                // apply loader source patches, ATs as source comments via
                // JST. NeoForge / Forge only; no-ops on Fabric.
                // Must run AFTER SourcesConfigurator so `genGameSources`
                // is on the root project by the time the named() lookup
                // fires.
                new LoaderPatchConfigurator(properties, activeLoader),
                // Production-install pipeline: invoke each loader's
                // official installer headlessly + parse the launch
                // profile. Compile + runtime classpath both consume
                // the install. NeoForge / Forge only.
                new LoaderInstallConfigurator(properties, activeLoader),
                // PublishingConfigurator runs LAST among the maven-publish wirings
                // so it sees the final state of jar/sourcesJar/shadowJar task wiring
                // when it wires the publication's primary artifact in afterEvaluate.
                new PublishingConfigurator(properties),
                // Mod-hosting publishing (Modrinth + CurseForge) runs after
                // PublishingConfigurator so it can also derive its primary artifact
                // from the same shadowJar/jar dispatch.
                new ModHostingPublishingConfigurator(properties, activeLoader),
                // Cleanup tasks — pure registration, no other state needed.
                new CleanupConfigurator(),
                // Standard-task reconfigurations (jar LICENSE + manifest, test
                // JUnit Platform + working dir). Last so it sees every other
                // configurator's task wiring already in place.
                new StandardTasksConfigurator(properties)
        );
        for (Configurator configurator : configurators) {
            configurator.apply(project);
        }

        project.getTasks().register("allaySetup", task -> {
            task.setGroup(AllayTaskGroups.SETUP);
            task.setDescription(
                    "Bootstrap the dev environment: resolve versions, patch game JARs, "
                            + "generate patched sources, and prepare the dev world. "
                            + "Run this after cloning or changing minecraft_version.");
            task.dependsOn("allayResolveVersions");
            task.dependsOn("patchGameJarForInjection");
            task.dependsOn("genPatchedGameSources");
            task.dependsOn("prepareDevWorld");
        });

        project.afterEvaluate(p -> {
            // Log whether anything's on libBundle. Detail (which libraries,
            // which versions) is intentionally not logged here — it would
            // force eager dependency resolution at afterEvaluate, which is
            // exactly what we're trying to avoid (the resolved-artifact walk
            // happens at shadowJar task time instead).
            int depCount = LibraryBundleConfigurator.libraryDepCount(p);
            if (depCount == 0) {
                p.getLogger().lifecycle("libBundle: (none)");
            } else {
                p.getLogger().lifecycle("libBundle: {} declared dep(s)", depCount);
            }
        });
    }

    /**
     * A project applies Allay in "umbrella mode" when it has no
     * {@code loader_version} AND has at least one Gradle subproject. Both
     * halves are load-bearing:
     *
     * <ul>
     *   <li>No {@code loader_version} alone isn't sufficient — a single-
     *       project consumer with an entirely empty {@code gradle.properties}
     *       would falsely look like an umbrella. That consumer should hit
     *       the existing required-property failure path, not silently
     *       become umbrella-quiet.</li>
     *   <li>Having subprojects alone isn't sufficient either — a project
     *       can have child subprojects (other Allay or non-Allay) AND still
     *       be a publishable loader build itself. The presence of a
     *       {@code loader_version} disambiguates: this project targets a
     *       loader, so run the full Allay configurator chain regardless
     *       of what its children are.</li>
     * </ul>
     *
     * <p>{@code project.getSubprojects()} is safe to read at apply time —
     * the project graph is fully built by {@code settings.gradle.kts}
     * before any plugin applies.
     */
    private static boolean isUmbrellaProject(Project project, AllayProperties properties) {
        return !properties.loaderVersion.isPresent() && !project.getSubprojects().isEmpty();
    }

    /**
     * True when {@code =latest} sentinels are in use but neither the committed
     * lockfile nor the per-user cache has data for the current MC version.
     * Reads the files, not the sentinel Provider chain (that stays lazy).
     */
    private static boolean sentinelCacheMissing(AllayProperties properties) {
        if (sentinelProperties(properties).isEmpty()) {
            return false;
        }

        String mc = properties.minecraftVersion.getOrNull();
        if (mc == null) {
            return false;
        }

        VersionDefaults.VersionPairing pairing = VersionDefaults.get(mc, properties.lockfileText().getOrNull(), properties.allayCacheRoot());
        if (pairing == null) {
            return true;
        }

        // A loader that ships after the lockfile was written leaves a null field in an otherwise present pairing.
        if (hasSentinelValue(properties.loaderVersion) && loaderVersionOf(pairing, properties.loader.getOrNull()) == null) {
            return true;
        }
        return false;
    }

    private static String loaderVersionOf(VersionDefaults.VersionPairing pairing, String loader) {
        return switch (loader == null ? "fabric" : loader) {
            case "fabric" -> pairing.loaders().fabric();
            case "neoforge" -> pairing.loaders().neoforge();
            case "forge" -> pairing.loaders().forge();
            default -> "";
        };
    }

    /**
     * Degraded mode for a project whose {@code =latest} sentinels can't
     * resolve yet (no version cache for this MC version). Applies
     * java-library so the IDE still sees a valid Java project, registers the
     * {@code libBundle} configurations, the {@code gametest} source set and
     * {@code prepareDevWorld} so consumer build scripts that reference them
     * still evaluate, and fails
     * the build at task-graph time — after task selection, so
     * {@code allayResolveVersions} itself always runs — for any other
     * requested task in this project.
     */
    private static void enterVersionResolveOnlyMode(Project project, AllayProperties properties) {
        String mc = properties.minecraftVersion.get();
        String offenders = String.join(", ", sentinelProperties(properties));
        project.getPluginManager().apply("java-library");
        // The build script still evaluates before the task-graph check below,
        // so the Allay surface scripts reference by name has to exist here too.
        LibraryBundleConfigurator.registerBundleConfigurations(project);
        GameTestConfigurator.createGameTestSourceSet(project);
        new DevWorldConfigurator().apply(project);
        project.getLogger().warn(
                "Allay: {} but no version data exists for MC {}.\n"
                        + "  Run `./gradlew allayResolveVersions` to fetch versions from"
                        + " the canonical mavens, then re-run your build.\n"
                        + "  Commit the " + VersionDefaultsCache.LOCKFILE_PATH + " it writes so clean"
                        + " checkouts and CI resolve without this step.\n"
                        + "  This task must be run after every minecraft_version change.\n"
                        + "  Until then this project is configured as version-resolve-only.",
                offenders, mc);

        // Placeholder for the CI-facing verify task. Its whole point is
        // to catch a build that configured no loader chain, and degraded
        // mode is exactly that state — but with the task unregistered,
        // asking for it fails with Gradle's "task not found", which says
        // nothing about the empty version cache. Registering a no-op here
        // lets task selection succeed so the whenReady check below reports
        // the actionable reason instead.
        project.getTasks().register(VerifyDerivedVersionsConfigurator.TASK_NAME, task -> {
            task.setGroup(AllayTaskGroups.SETUP);
            task.setDescription(
                    "Unavailable: this project is in version-resolve-only mode.");
        });

        String projectPath = project.getPath();
        project.getGradle().getTaskGraph().whenReady(graph -> {
            boolean hasOtherTask = graph.getAllTasks().stream()
                    .filter(task -> task.getProject().getPath().equals(projectPath))
                    .anyMatch(task -> !task.getName().equals("allayResolveVersions"));
            if (hasOtherTask) {
                throw new org.gradle.api.GradleException(
                        "Allay could not resolve " + offenders + " for project '" + projectPath
                                + "': no version data cached for MC " + mc + ".\n"
                                + "Run `./gradlew allayResolveVersions` once, then re-run this build"
                                + " (and commit " + VersionDefaultsCache.LOCKFILE_PATH + ").");
            }
        });
    }

    /**
     * The {@code <name>=latest} assignments actually present, in the order
     * a consumer would find them in {@code gradle.properties}. Naming them
     * is the difference between an error a reader can act on and one that
     * sends them hunting through three files for which property is the
     * offender.
     */
    private static List<String> sentinelProperties(AllayProperties properties) {
        List<String> named = new ArrayList<>();
        if (hasSentinelValue(properties.loaderVersion)) named.add("loader_version");
        if (hasSentinelValue(properties.fabricVersion)) named.add("fabric_version");
        if (hasSentinelValue(properties.modMenuVersion)) named.add("mod_menu_version");
        return named.stream().map(name -> name + "=" + VersionDefaults.SENTINEL).toList();
    }

    private static boolean hasSentinelValue(org.gradle.api.provider.Provider<String> provider) {
        String val = provider.getOrNull();
        return val != null && VersionDefaults.isSentinel(val);
    }
}
