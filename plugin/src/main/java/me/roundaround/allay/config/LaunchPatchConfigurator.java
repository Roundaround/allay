package me.roundaround.allay.config;

import me.roundaround.allay.AllayProperties;
import me.roundaround.allay.game.FetchGameJarsTask;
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
 * <h2>Forge: deferred</h2>
 *
 * Forge's BootstrapLauncher chain has its own discovery path; verifying
 * whether the same sentinel-injection trick works (the analogous file
 * would be {@code META-INF/mods.toml}) is best done after a separate test
 * pass. This configurator currently no-ops for Forge as well.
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
        if (activeLoader != LoaderProfile.NEOFORGE) {
            return;
        }

        String version = properties.minecraftVersion.get();
        File outDir = new File(project.getProjectDir(),
                ".gradle/allay/game/versions/" + version);
        File outJar = new File(outDir, "runtime-client.jar");

        TaskProvider<FetchGameJarsTask> fetchGameJars = project.getRootProject().getTasks()
                .named("fetchGameJars", FetchGameJarsTask.class);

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
}
