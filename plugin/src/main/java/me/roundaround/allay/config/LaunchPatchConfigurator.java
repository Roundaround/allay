package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.game.FetchGameJarsTask;
import me.roundaround.allay.game.HoistedTaskNames;
import me.roundaround.allay.gamepatch.PatchClientJarForLaunchTask;
import me.roundaround.allay.runs.LoaderProfile;
import org.gradle.api.Project;
import org.gradle.api.tasks.TaskProvider;

import java.io.File;

/**
 * Loader-specific runtime-side game-JAR patching. Pairs with
 * {@link GameArtifactConfigurator} (which wires the raw Mojang client JAR
 * onto {@code runtimeOnly} loader-agnostically) and
 * {@link PatchGameJarConfigurator} (which wires the AL-015 compile-side
 * patched JAR onto {@code compileOnly}).
 *
 * <h2>Why a separate configurator</h2>
 *
 * {@link GameArtifactConfigurator}'s class javadoc declares it stays loader-
 * agnostic — Mojang's artifact-resolution pipeline doesn't depend on the
 * target loader. The runtime-side launch patch IS loader-specific (only
 * NeoForge needs the sentinel TOML; Fabric and Quilt run the raw JAR
 * directly without any GameLocator equivalent). Keeping that logic out of
 * {@code GameArtifactConfigurator}'s loader-agnostic path is reason enough
 * for the split, even though the {@code runtimeOnly} dep swap happens
 * over there (gated on {@link LoaderProfile#NEOFORGE} via the activeLoader
 * parameter threaded through {@code GameArtifactConfigurator}'s constructor).
 *
 * <h2>NeoForge: client.jar sentinel</h2>
 *
 * NeoForge's {@code GameLocator} claims the raw Mojang launcher jar as
 * "obfuscated" (its heuristic predates the official-mappings launcher JAR
 * shipping deobfuscated classes natively in MC 26.1+). The claim is
 * suppressed when the jar contains {@code META-INF/neoforge.mods.toml};
 * {@link PatchClientJarForLaunchTask} copies the raw jar and injects a
 * minimal sentinel TOML so the jar passes the claim heuristic. See that
 * task's javadoc for the full GameLocator interaction.
 *
 * <h2>Fabric / Quilt: no-op</h2>
 *
 * Fabric Loader and Quilt Loader's KnotClient pick the Minecraft classes
 * straight off the classpath without a "claimed jar" heuristic — the raw
 * client JAR works as-is. The configurator early-returns for these loaders
 * so no extra task / no extra cache entry materialises.
 *
 * <h2>Forge: client-extra rename</h2>
 *
 * Forge's {@code ForgeUserdevLaunchHandler.getMinecraftPaths} calls
 * {@code findJarOnClasspath(legacyCP, "client-extra")} expecting a jar
 * whose filename starts with {@code client-extra} (the
 * {@code findJarOnClasspath} match is a plain {@code name.startsWith(prefix)}
 * check on the basename). FG6 normally produces this by splitting MC's
 * non-class resources into a sibling artifact at
 * {@code net.minecraft:client-extra:VERSION}. Allay doesn't run FG6's
 * split-and-rebuild pipeline, so the raw {@code client.jar} doesn't
 * satisfy the prefix match and runClient bails at
 * {@code CommonDevLaunchHandler.findJarOnClasspath} with
 * {@code IllegalStateException: Could not find client-extra in classpath}.
 *
 * {@link PatchClientJarForLaunchTask} repurposes its "rename + strip
 * signatures" surface (its sentinel inject is optional) to produce a
 * copy of the raw Mojang client.jar at
 * {@code .gradle/allay/loader/client-extra-{mcVersion}.jar}. The
 * resulting jar carries all of Mojang's class + resource content unchanged
 * (signatures dropped so it loads cleanly). Forge's
 * {@code getMinecraftOnly(extra, forge)} UnionFS over this jar + the
 * existing {@code forge-{mcVer}-{forgeVer}-universal.jar} on the
 * classpath gives FML a complete MC module: MC classes pass through from
 * the {@code extra} jar (forced by the {@code base.equals(extraPath)}
 * branch of the union filter), MC resources too, and forge's overlay
 * pulls in via the {@code forge} side minus its own packages.
 *
 * {@link GameArtifactConfigurator}'s Forge runtimeOnly wiring swaps the
 * raw {@code client.jar} for this renamed copy so the dev classpath
 * carries one MC-bearing jar with the matching prefix, not two
 * differently-named copies.
 */
public final class LaunchPatchConfigurator implements Configurator {

    /**
     * Task name that {@link GameArtifactConfigurator}'s NeoForge branch
     * looks up to retrieve this configurator's patched JAR. The constant
     * lives here (the task's producer) so a future refactor that moves
     * the registration somewhere else automatically updates both sides.
     */
    public static final String PATCH_CLIENT_JAR_FOR_LAUNCH_TASK = "patchClientJarForLaunch";

    /**
     * Task name {@link GameArtifactConfigurator}'s Forge branch looks
     * up to retrieve the {@code client-extra-{mcVersion}.jar} rename.
     */
    public static final String PRODUCE_CLIENT_EXTRA_FOR_FORGE_TASK = "produceClientExtraForForge";

    /**
     * Task name {@link me.roundaround.allay.config.RunConfigConfigurator}
     * looks up to retrieve the merged classes+resources directory for
     * Forge's JavaExec classpath. AL-043 — see
     * {@link me.roundaround.allay.gamepatch.MergeForgeMainOutputsTask}
     * for the split-package this works around.
     */
    public static final String MERGE_FORGE_MAIN_OUTPUTS_TASK = "mergeForgeMainOutputs";

    /**
     * Task name {@link RunConfigConfigurator} looks up to gate
     * Forge's {@code fmlearlydisplay} splash off for runClient.
     * Linux + Forge + opt-out flag check happens at registration
     * time; for non-matching combinations the task isn't registered
     * and the RunConfig-side {@code namedTry} lookup no-ops cleanly.
     * AL-045 — see
     * {@link me.roundaround.allay.gamepatch.DisableForgeEarlyWindowTask}
     * for the Wayland-GLFW interaction this works around.
     */
    public static final String DISABLE_FORGE_EARLY_WINDOW_TASK = "disableForgeEarlyWindow";


    /**
     * Template for the {@code META-INF/neoforge.mods.toml} content injected
     * into the runtime-side client.jar. Two roles:
     *
     * <ol>
     *   <li>Its presence in {@code META-INF/} suppresses NeoForge
     *       GameLocator's "claim the unmodified launcher jar" heuristic
     *       (the heuristic predates MC 26.1+ shipping deobfuscated launcher
     *       jars natively).</li>
     *   <li>It declares the {@code minecraft} mod with the project's
     *       configured Minecraft version. {@link MinecraftModInfo}'s
     *       synthesised version (from {@code version.json}) carries the
     *       same id, but NeoForge's {@code JarModsDotTomlModFileReader}
     *       picks the jar up as a mod file via this TOML too — if the
     *       TOML were empty, that reader would parse no mods and produce
     *       a corrupt mod-file entry; the synthesised minecraft mod from
     *       GameLocator would be the only valid one, but the pipeline
     *       would still error on the empty TOML.</li>
     * </ol>
     *
     * <p>The {@code %s} is replaced at task time with the project's
     * {@code minecraft_version} property so the declared version matches
     * the cached jar.
     */
    private static final String NEOFORGE_SENTINEL_TEMPLATE = """
            # Mod manifest injected by Allay's :patchClientJarForLaunch task. Two
            # purposes: (a) the file's mere presence suppresses NeoForge GameLocator's
            # "claim the unmodified launcher jar" heuristic so the deobfuscated
            # Minecraft classes in this jar are visible to RequiredSystemFiles.find;
            # (b) JarModsDotTomlModFileReader picks the jar up as a mod file via this
            # TOML and needs at least one [[mods]] entry to parse cleanly.
            modLoader = "minecraft"
            loaderVersion = "1"
            license = "Mojang Studios, All Rights Reserved"

            [[mods]]
            modId = "minecraft"
            version = "%s"
            displayName = "Minecraft"
            description = "Minecraft"
            """;

    private final AllayProperties properties;
    private final LoaderProfile activeLoader;

    public LaunchPatchConfigurator(AllayProperties properties, LoaderProfile activeLoader) {
        this.properties = properties;
        this.activeLoader = activeLoader;
    }

    @Override
    public void apply(Project project) {
        if (activeLoader == LoaderProfile.NEOFORGE) {
            applyNeoForge(project);
        } else if (activeLoader == LoaderProfile.FORGE) {
            applyForge(project);
        }
    }

    private void applyNeoForge(Project project) {
        String version = properties.minecraftVersion.get();
        File outDir = new File(project.getProjectDir(),
                ".gradle/allay/game/versions/" + version);
        File outJar = new File(outDir, "runtime-client.jar");

        TaskProvider<FetchGameJarsTask> fetchGameJars = project.getRootProject().getTasks()
                .named(HoistedTaskNames.forVersion("fetchGameJars", version), FetchGameJarsTask.class);

        project.getTasks().register(
                PATCH_CLIENT_JAR_FOR_LAUNCH_TASK, PatchClientJarForLaunchTask.class, task -> {
                    task.getRawClientJar().set(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile));
                    task.getSentinelEntryPath().set("META-INF/neoforge.mods.toml");
                    task.getSentinelEntryContent().set(
                            NEOFORGE_SENTINEL_TEMPLATE.formatted(version));
                    // Minecraft-Dists: required by NeoForgeDevDistCleaner so
                    // the dist-masking pass can decide which classes to hide
                    // (none, in our case — we only ship the client jar so
                    // every class is dist=client). FMLLoader fails with
                    // "neodev_missing_dists_attribute" without it.
                    task.getMainManifestOverlay().put("Minecraft-Dists", "client");
                    task.getPatchedJar().fileValue(outJar);
                });
    }

    private void applyForge(Project project) {
        String version = properties.minecraftVersion.get();
        // .gradle/allay/loader/ is the per-loader-subproject cache
        // location for synthesized loader-specific artifacts
        // (NeoForgeCoremodPatchConfigurator's patched neoforge-universal
        // jar lives here too). Filename starts with `client-extra-` so
        // CommonDevLaunchHandler.findJarOnClasspath's prefix-match
        // ("client-extra") picks it up regardless of MC version suffix.
        File outDir = new File(project.getProjectDir(), ".gradle/allay/loader");
        File outJar = new File(outDir, "client-extra-" + version + ".jar");

        TaskProvider<FetchGameJarsTask> fetchGameJars = project.getRootProject().getTasks()
                .named(HoistedTaskNames.forVersion("fetchGameJars", version), FetchGameJarsTask.class);

        // AL-045 Forge fmlearlydisplay opt-out — written only when the
        // opt-out flag is `true` AND the active OS is Linux. The
        // Wayland-GLFW interaction is only an issue on Linux Wayland
        // sessions; Windows / macOS get the dev splash unchanged.
        if (properties.forgeDisableEarlyWindow.get()
                && "linux".equalsIgnoreCase(
                        me.roundaround.allay.game.RuleEvaluator.OsInfo.current().name())) {
            File runDir = new File(project.getProjectDir(), "run");
            File fmlToml = new File(new File(runDir, "config"), "fml.toml");
            project.getTasks().register(
                    DISABLE_FORGE_EARLY_WINDOW_TASK,
                    me.roundaround.allay.gamepatch.DisableForgeEarlyWindowTask.class, task -> {
                        task.getFmlTomlFile().fileValue(fmlToml);
                    });
        }

        org.gradle.api.tasks.SourceSet mainSourceSet = project.getExtensions()
                .getByType(org.gradle.api.plugins.JavaPluginExtension.class)
                .getSourceSets().getByName(org.gradle.api.tasks.SourceSet.MAIN_SOURCE_SET_NAME);
        File mergedDir = new File(project.getProjectDir(), ".gradle/allay/loader/forge-main-merged");
        project.getTasks().register(
                MERGE_FORGE_MAIN_OUTPUTS_TASK,
                me.roundaround.allay.gamepatch.MergeForgeMainOutputsTask.class, task -> {
                    // Source-set output: classesDirs (one per JVM
                    // language) + resourcesDir. Wired as a FileCollection
                    // so Gradle's @InputFiles fingerprinting picks each
                    // up; ordering follows the declaration order
                    // (classesDirs first, resourcesDir second) so any
                    // file collision keeps the resources copy.
                    task.getInputDirectories().from(mainSourceSet.getOutput().getClassesDirs());
                    task.getInputDirectories().from(project.provider(() ->
                            mainSourceSet.getOutput().getResourcesDir()));
                    task.getMergedDirectory().set(mergedDir);
                    // The merge must observe finished classes + resources
                    // outputs so its mirror reflects what the next runClient
                    // will pull from the same dirs.
                    task.dependsOn(project.getTasks().named("classes"));
                });

        project.getTasks().register(
                PRODUCE_CLIENT_EXTRA_FOR_FORGE_TASK, PatchClientJarForLaunchTask.class, task -> {
                    task.getRawClientJar().set(fetchGameJars.flatMap(FetchGameJarsTask::getClientJarFile));
                    // No sentinel inject for Forge — Forge's
                    // MinecraftLocator synthesizes the "minecraft"
                    // mod-file entry in memory from getMinecraftPaths()
                    // without needing a META-INF/mods.toml on disk. An
                    // injected sentinel actually trips ClasspathLocator
                    // with "Missing required field mandatory in
                    // dependency" because the locator picks up the jar
                    // as a candidate mod and applies stricter validation
                    // than the synthetic path does. The rename of the
                    // output filename is what satisfies Forge's
                    // findJarOnClasspath("client-extra") prefix match;
                    // the strip-signatures behavior the task ships by
                    // default keeps the rename valid (signatures over
                    // the original filename break once the file is
                    // copied).
                    task.getPatchedJar().fileValue(outJar);
                });

    }
}
